import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Calendar;
import java.util.Date;
import java.util.Hashtable;
import java.util.Vector;
import javax.microedition.io.Connector;
import javax.microedition.io.HttpConnection;
import javax.microedition.lcdui.Alert;
import javax.microedition.lcdui.AlertType;
import javax.microedition.lcdui.Canvas;
import javax.microedition.lcdui.Command;
import javax.microedition.lcdui.CommandListener;
import javax.microedition.lcdui.Display;
import javax.microedition.lcdui.Displayable;
import javax.microedition.lcdui.Font;
import javax.microedition.lcdui.Form;
import javax.microedition.lcdui.Graphics;
import javax.microedition.lcdui.Image;
import javax.microedition.lcdui.StringItem;
import javax.microedition.lcdui.TextBox;
import javax.microedition.lcdui.TextField;
import javax.microedition.midlet.MIDlet;
import javax.microedition.rms.RecordStore;


/**
 * Окно переписки на своём Canvas: сверху полоска с «назад», аватаркой и названием, дальше сообщения-бабблы
 * (собеседник слева с именем над баблом, я справа и цветом), внизу строка ввода с «самолётиком» и нижняя панель.
 * Выйти: правая кнопка или стрелка. Отправить: меню «Функции» или самолётик.
 */
final class ChatUi extends Canvas implements Flingable {
    private final Max app;
    private String title = "";
    private Vector msgs = new Vector();
    private String draft = "";
    private String toast = null;
    private int scroll = 0;
    private boolean toBottom = true;

    // Автообновление открытого чата и подгрузка старых сообщений
    private static final int POLL_MS = 5000;
    private boolean pollOn = false;
    private boolean pollAlive = false;
    private boolean hasMore = false;
    private boolean olderLoading = false;
    private boolean shiftPending = false;
    private int shiftBase = 0;
    private int[] mSep = new int[0]; // высота разделителя с датой перед сообщением (0 - нет)

    private boolean menuOpen = false;
    private int menuSel = 0;

    // кэш раскладки сообщений
    private Vector layMsgs = null;
    private int layW = -1;
    private Vector[] mLines = new Vector[0];
    private int[] mTop = new int[0];
    private int[] mBw = new int[0];
    private int[] mBh = new int[0];
    private int[] mName = new int[0];
    private int contentH = 0;

    // геометрия кадра
    private int w;
    private int h;
    private int barH;
    private int headH;
    private int inH;
    private int vh;

    // нажатия
    private int ptrX;
    private int ptrY;
    private int lastY;
    private boolean ptrView;
    private boolean dragged;
    private int pressedBar = 0;
    private boolean flingStopped = false;
    private final Fling fling = new Fling(this);

    ChatUi(Max app) {
        this.app = app;
        try {
            setFullScreenMode(true);
        } catch (Throwable e) {
        }
    }

    private String s(int id) {
        return Ui.str(app.ui.lang, id);
    }

    private String[] items() {
        return new String[] {s(Ui.S_SEND), s(Ui.S_REFRESH)};
    }

    // ---------- Данные ----------

    void open(String title) {
        this.title = title;
        this.msgs = new Vector();
        this.draft = "";
        this.layMsgs = null;
        this.toBottom = true;
        this.menuOpen = false;
        this.hasMore = false;
        this.olderLoading = false;
        this.shiftPending = false;
        repaint();
    }

    void setMessages(Vector m, boolean more) {
        msgs = m;
        layMsgs = null;
        toBottom = true;
        hasMore = more;
        olderLoading = false;
        shiftPending = false;
        repaint();
    }

    private boolean sameList(Vector a, Vector b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            Msg x = (Msg) a.elementAt(i);
            Msg y = (Msg) b.elementAt(i);
            if (!x.id.equals(y.id) || !x.text.equals(y.text)
                    || x.readKnown != y.readKnown || x.read != y.read) {
                return false;
            }
        }
        return true;
    }

    private boolean hasId(String id) {
        Vector cur = msgs;
        for (int i = 0; i < cur.size(); i++) {
            if (((Msg) cur.elementAt(i)).id.equals(id)) {
                return true;
            }
        }
        return false;
    }

    /** Автообновление: подмешивает свежие сообщения, не трогая загруженную ранее историю и прокрутку. */
    void mergeLatest(Vector latest) {
        if (latest.size() == 0) {
            return;
        }
        Vector cur = msgs;
        boolean receiptsChanged = syncReadMarkers(cur, latest);
        long firstTs = ((Msg) latest.elementAt(0)).ts;
        Vector out = new Vector();
        for (int i = 0; i < cur.size(); i++) {
            Msg m = (Msg) cur.elementAt(i);
            if (m.ts >= firstTs) {
                break;
            }
            out.addElement(m);
        }
        for (int i = 0; i < latest.size(); i++) {
            out.addElement(latest.elementAt(i));
        }
        if (sameList(out, cur) && !receiptsChanged) {
            return;
        }
        boolean atBottom = scroll >= maxScroll() - 4;
        msgs = out;
        layMsgs = null;
        if (atBottom) {
            toBottom = true;
        }
        repaint();
    }

    private boolean syncReadMarkers(Vector current, Vector latest) {
        long recipientMark = -1;
        for (int i = 0; i < current.size(); i++) {
            Msg m = (Msg) current.elementAt(i);
            recipientMark = Math.max(recipientMark, m.recipientReadMark);
        }
        for (int i = 0; i < latest.size(); i++) {
            Msg m = (Msg) latest.elementAt(i);
            recipientMark = Math.max(recipientMark, m.recipientReadMark);
        }

        boolean changed = false;
        for (int i = 0; i < current.size(); i++) {
            Msg m = (Msg) current.elementAt(i);
            if (m.mine && recipientMark >= 0) {
                boolean read = m.ts <= recipientMark;
                if (!m.readKnown || m.read != read) {
                    changed = true;
                }
                m.readKnown = true;
                m.read = read;
                m.recipientReadMark = recipientMark;
            }
        }
        return changed;
    }

    void toEnd() {
        toBottom = true;
        repaint();
    }

    boolean isAtBottom() {
        return toBottom || scroll >= maxScroll() - 4;
    }

    long oldestTs() {
        Vector cur = msgs;
        return cur.size() == 0 ? 0 : ((Msg) cur.elementAt(0)).ts;
    }

    void olderDone() {
        olderLoading = false;
        repaint();
    }

    /** Подгрузка вверх: старые сообщения встают в начало, а то, что видно на экране, остаётся на месте. */
    void prependOlder(Vector older) {
        Vector cur = msgs;
        Vector out = new Vector();
        for (int i = 0; i < older.size(); i++) {
            Msg m = (Msg) older.elementAt(i);
            if (!hasId(m.id)) {
                out.addElement(m);
            }
        }
        if (out.size() == 0) {
            hasMore = false;
            repaint();
            return;
        }
        for (int i = 0; i < cur.size(); i++) {
            out.addElement(cur.elementAt(i));
        }
        hasMore = older.size() >= Max.PAGE;
        shiftBase = contentH;
        shiftPending = true;
        msgs = out;
        layMsgs = null;
        repaint();
    }

    private void maybeOlder() {
        if (hasMore && !olderLoading && scroll <= 2 && msgs.size() > 0) {
            olderLoading = app.loadOlder();
        }
    }

    protected void showNotify() {
        synchronized (this) {
            pollOn = true;
            if (pollAlive) {
                return;
            }
            pollAlive = true;
        }
        new Thread(new Runnable() {
            public void run() {
                int waited = 0;
                while (true) {
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                    }
                    synchronized (ChatUi.this) {
                        if (!pollOn) {
                            pollAlive = false;
                            return;
                        }
                    }
                    waited += 500;
                    if (waited >= POLL_MS) {
                        waited = 0;
                        app.pollChat();
                    }
                }
            }
        }).start();
    }

    protected void hideNotify() {
        synchronized (this) {
            pollOn = false;
        }
    }

    void setDraft(String t) {
        draft = t == null ? "" : t;
        repaint();
    }

    void clearDraft() {
        draft = "";
        repaint();
    }

    void setStatus(String t) {
        toast = t;
        repaint();
    }

    private void send() {
        String t = draft.trim();
        if (t.length() > 0) {
            app.sendMessage(t);
        }
    }

    // ---------- Раскладка ----------

    private void layout() {
        w = getWidth();
        h = getHeight();
        barH = Gfx.barH(w, h);
        headH = Gfx.headH(barH);
        inH = Math.max(Ui.F_MED.getHeight() + 14, 32);
        vh = h - barH;
    }

    private void relayout() {
        Vector ms = msgs;
        if (ms == layMsgs && layW == w) {
            return;
        }
        int n = ms.size();
        mLines = new Vector[n];
        mTop = new int[n];
        mBw = new int[n];
        mBh = new int[n];
        mName = new int[n];
        mSep = new int[n];
        int pad = 7;
        int maxBub = w * 78 / 100;
        int lhM = Ui.F_MED.getHeight();
        int sh = Ui.F_SMALL.getHeight();
        int y = 8;
        int prevDay = -1;
        for (int i = 0; i < n; i++) {
            Msg m = (Msg) ms.elementAt(i);
            Vector lines = Gfx.wrapText(m.text, Ui.F_MED, maxBub - 2 * pad);
            mLines[i] = lines;
            int tw = 0;
            for (int k = 0; k < lines.size(); k++) {
                tw = Math.max(tw, Ui.F_MED.stringWidth((String) lines.elementAt(k)));
            }
            tw = Math.max(tw, Ui.F_SMALL.stringWidth(m.time));
            mBw[i] = tw + 2 * pad;
            mBh[i] = pad + lines.size() * lhM + 2 + sh + 4;
            mName[i] = (!m.mine && m.who.length() > 0) ? sh + 2 : 0;
            mSep[i] = m.day != prevDay ? sh + 12 : 0; // разделитель с датой при смене дня
            prevDay = m.day;
            mTop[i] = y;
            y += mSep[i] + mName[i] + mBh[i] + 6;
        }
        contentH = y;
        layMsgs = ms;
        layW = w;
    }

    private int viewTop() {
        return headH;
    }

    private int viewBot() {
        return vh - inH;
    }

    private int maxScroll() {
        return Math.max(0, contentH - (viewBot() - viewTop()));
    }

    // ---------- Рисование ----------

    protected void paint(Graphics g) {
        layout();
        relayout();
        if (shiftPending && layMsgs == msgs) {
            scroll += contentH - shiftBase; // старые сообщения добавлены сверху: держим прежнее место на экране
            shiftPending = false;
        }
        if (toBottom) {
            scroll = maxScroll();
            toBottom = false;
        }
        if (scroll > maxScroll()) {
            scroll = maxScroll();
        }
        if (scroll < 0) {
            scroll = 0;
        }
        g.setClip(0, 0, w, h);
        g.setColor(Gfx.BG);
        g.fillRect(0, 0, w, h);

        drawMessages(g);
        g.setClip(0, 0, w, h);
        drawHead(g);
        drawInput(g);
        if (toast != null) {
            Gfx.toast(g, w, vh - inH, toast);
        }
        if (menuOpen) {
            Gfx.menu(g, w, vh, items(), menuSel);
        }
        Gfx.bar(g, w, vh, barH, menuOpen ? "OK" : s(Ui.S_OPTIONS), s(Ui.S_BACK), pressedBar);
    }

    private void drawMessages(Graphics g) {
        int top = viewTop();
        int bot = viewBot();
        g.setClip(0, top, w, bot - top);
        Vector ms = layMsgs;
        int n = ms == null ? 0 : ms.size();
        if (n == 0) {
            if (toast == null) {
                g.setFont(Ui.F_MED);
                g.setColor(Gfx.GREY);
                g.drawString(s(Ui.S_NOMSG), w / 2, top + (bot - top) / 2, Graphics.TOP | Graphics.HCENTER);
            }
            return;
        }
        // если сообщений мало, прижимаем их к полю ввода
        int off = Math.max(0, (bot - top) - contentH);
        int lhM = Ui.F_MED.getHeight();
        int sh = Ui.F_SMALL.getHeight();
        int pad = 7;
        for (int i = 0; i < n; i++) {
            int y = top + off + mTop[i] - scroll;
            if (y > bot || y + mSep[i] + mName[i] + mBh[i] < top) {
                continue;
            }
            Msg m = (Msg) ms.elementAt(i);
            if (mSep[i] > 0) {
                String dl = Max.dayLabel(m.day, app.ui.lang);
                g.setFont(Ui.F_SMALL);
                int dw = Ui.F_SMALL.stringWidth(dl) + 20;
                g.setColor(0x3C3C3C);
                g.fillRoundRect((w - dw) / 2, y + 2, dw, sh + 6, 12, 12);
                g.setColor(0xC8C8C8);
                g.drawString(dl, w / 2, y + 5, Graphics.TOP | Graphics.HCENTER);
                y += mSep[i];
            }
            int bw = mBw[i];
            int bh = mBh[i];
            int bx = m.mine ? w - 8 - bw : 8;
            if (mName[i] > 0) {
                g.setFont(Gfx.F_NAME);
                g.setColor(Gfx.colorOf(m.who));
                g.drawString(Ui.fit(m.who, Gfx.F_NAME, w - 24), bx + 4, y, Graphics.TOP | Graphics.LEFT);
            }
            int by = y + mName[i];
            Gfx.gradRoundRect(g, bx, by, bw, bh, 14, 14,
                    m.mine ? Gfx.MINE_LIGHT : Gfx.OTHER_LIGHT,
                    m.mine ? Gfx.MINE_DARK : Gfx.OTHER_DARK);
            g.setFont(Ui.F_MED);
            g.setColor(Gfx.WHITE);
            Vector lines = mLines[i];
            for (int k = 0; k < lines.size(); k++) {
                g.drawString((String) lines.elementAt(k), bx + pad, by + pad - 2 + k * lhM,
                        Graphics.TOP | Graphics.LEFT);
            }
            g.setFont(Ui.F_SMALL);
            g.setColor(m.mine ? 0xCFCBF5 : Gfx.GREY);
            g.drawString(m.time, bx + bw - pad, by + bh - sh - 3, Graphics.TOP | Graphics.RIGHT);
            if (m.mine && m.readKnown && !m.read) {
                int sx = bx - 9;
                int sy = by + bh - 9;
                g.setColor(Gfx.MINE);
                g.fillArc(sx, sy, 6, 6, 0, 360);
            }
        }
    }

    private void drawHead(Graphics g) {
        Gfx.head(g, w, headH);
        int cy = headH / 2;
        // стрелка «назад»
        int a = headH / 5;
        int ax = headH / 3;
        g.setColor(Gfx.WHITE);
        for (int d = 0; d < 3; d++) {
            g.drawLine(ax + a + d, cy - a, ax + d, cy);
            g.drawLine(ax + d, cy, ax + a + d, cy + a);
        }
        // круглая заглушка аватарки
        int r = (headH - 8) / 2;
        int cx = headH + r - 2;
        Gfx.avatar(g, cx, cy, r, title);
        g.setFont(Ui.F_TITLE_S);
        g.setColor(Gfx.WHITE);
        int tx = cx + r + 8;
        g.drawString(Ui.fit(title, Ui.F_TITLE_S, w - tx - 8), tx, (headH - Ui.F_TITLE_S.getHeight()) / 2,
                Graphics.TOP | Graphics.LEFT);
    }

    private int btnSize() {
        return inH - 6;
    }

    private void drawInput(Graphics g) {
        int iy = vh - inH;
        Gfx.gradV(g, 0, iy, w, inH, 0x303030, 0x262626);
        g.setColor(0x4A4A4A);
        g.drawLine(0, iy, w - 1, iy);
        int btn = btnSize();
        int bx = w - 6 - btn;
        int by = iy + 3;
        int fx = 6;
        int fw = bx - 6 - fx;
        int fy = iy + 4;
        int fh = inH - 8;
        g.setColor(0x1E1E1E);
        g.fillRect(fx, fy, fw, fh);
        g.setColor(0x525252);
        g.drawRect(fx, fy, fw - 1, fh - 1);
        g.setFont(Ui.F_MED);
        String t = draft.replace('\n', ' ');
        int ty = fy + (fh - Ui.F_MED.getHeight()) / 2;
        g.setClip(fx + 1, fy + 1, fw - 2, fh - 2);
        if (t.length() == 0) {
            g.setColor(0x777777);
            g.drawString(s(Ui.S_MSGHINT), fx + 6, ty, Graphics.TOP | Graphics.LEFT);
        } else {
            // показываем конец строки, если она не влезает
            int st = 0;
            while (st < t.length() - 1 && Ui.F_MED.stringWidth(t.substring(st)) > fw - 12) {
                st++;
            }
            g.setColor(Gfx.WHITE);
            g.drawString(t.substring(st), fx + 6, ty, Graphics.TOP | Graphics.LEFT);
        }
        g.setClip(0, 0, w, h);
        boolean can = draft.trim().length() > 0;
        g.setColor(can ? Gfx.MINE : 0x474747);
        g.fillRoundRect(bx, by, btn, btn, 10, 10);
        // самолётик
        int cx = bx + btn / 2;
        int cy = by + btn / 2;
        int sz = btn / 4;
        g.setColor(can ? 0xFFFFFF : 0x999999);
        g.fillTriangle(cx - sz - 1, cy - sz, cx + sz + 2, cy, cx - sz / 3, cy);
        g.setColor(can ? 0xCFCBF5 : 0x6E6E6E);
        g.fillTriangle(cx - sz - 1, cy + sz, cx + sz + 2, cy, cx - sz / 3, cy);
    }

    // ---------- Управление ----------

    private void menuAct(int i) {
        menuOpen = false;
        if (i == 0) {
            send();
        } else if (i == 1) {
            app.refreshHistory();
        }
        repaint();
    }

    protected void keyPressed(int code) {
        int ga = 0;
        try {
            ga = getGameAction(code);
        } catch (IllegalArgumentException e) {
        }
        int step = Ui.F_MED.getHeight() * 2;
        if (code == -7 || code == -22) {
            if (menuOpen) {
                menuOpen = false;
            } else {
                app.backToChats();
            }
        } else if (code == -6 || code == -21) {
            if (menuOpen) {
                menuAct(menuSel);
            } else {
                menuOpen = true;
                menuSel = 0;
            }
        } else if (menuOpen) {
            if (ga == Canvas.UP) {
                menuSel = Math.max(0, menuSel - 1);
            } else if (ga == Canvas.DOWN) {
                menuSel = Math.min(1, menuSel + 1);
            } else if (ga == Canvas.FIRE) {
                menuAct(menuSel);
            } else {
                menuOpen = false;
            }
        } else if (ga == Canvas.UP) {
            scroll = Math.max(0, scroll - step);
            maybeOlder();
        } else if (ga == Canvas.DOWN) {
            scroll = Math.min(maxScroll(), scroll + step);
        } else if (ga == Canvas.FIRE) {
            app.editDraft(draft);
        }
        repaint();
    }

    public boolean scrollBy(int dy) {
        int ns = scroll + dy;
        boolean ok = true;
        int mx = maxScroll();
        if (ns < 0) {
            ns = 0;
            ok = false;
        }
        if (ns > mx) {
            ns = mx;
            ok = false;
        }
        scroll = ns;
        maybeOlder();
        repaint();
        return ok;
    }

        protected void pointerPressed(int x, int y) {
        ptrX = x;
        ptrY = y;
        lastY = y;
        dragged = false;
        ptrView = y < vh;
        pressedBar = ptrView ? 0 : (x < w / 2 ? 1 : 2);
        flingStopped = fling.down(y);
        repaint();
    }

        protected void pointerDragged(int x, int y) {
        if (!ptrView || menuOpen || ptrY < headH || ptrY >= viewBot()) {
            return;
        }
        fling.move(y);
        if (!dragged && Math.abs(y - ptrY) > 8) {
            dragged = true;
        }
        if (dragged) {
            scroll += lastY - y;
            if (scroll < 0) {
                scroll = 0;
            }
            if (scroll > maxScroll()) {
                scroll = maxScroll();
            }
            lastY = y;
            maybeOlder();
            repaint();
        }
    }

    protected void pointerReleased(int x, int y) {
        int bar = pressedBar;
        pressedBar = 0;
        if (bar != 0) {
            if (y >= vh && (x < w / 2 ? 1 : 2) == bar) {
                keyPressed(bar == 1 ? -6 : -7);
            }
            repaint();
            return;
        }
        if (dragged) {
            fling.up();
        }
        if (dragged || !ptrView || flingStopped) {
            repaint();
            return;
        }
        if (menuOpen) {
            int i = Gfx.menuHit(w, vh, items(), x, y);
            if (i >= 0) {
                menuAct(i);
            } else {
                menuOpen = false;
            }
            repaint();
            return;
        }
        if (y < headH) {
            if (x < headH + 4) {
                app.backToChats();
            }
        } else if (y >= vh - inH) {
            int btn = btnSize();
            if (x >= w - 6 - btn - 4) {
                send();
            } else {
                app.editDraft(draft);
            }
        }
        repaint();
    }
}
