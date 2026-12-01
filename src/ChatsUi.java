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
 * Список чатов на своём Canvas: аватарка-заглушка, название, последнее сообщение, счётчик непрочитанных.
 * Левая кнопка - меню «Функции» (обновить, настройки, выйти из аккаунта), правая - выход.
 */
final class ChatsUi extends Canvas implements Flingable {
    private final Max app;
    private Vector titles = new Vector();
    private Vector lasts = new Vector();
    private Vector unread = new Vector();
    private int sel = 0;
    private int scroll = 0;
    private String toast = null;

    private boolean menuOpen = false;
    private int menuSel = 0;

    // геометрия кадра (нужна для нажатий)
    private int w;
    private int h;
    private int barH;
    private int headH;
    private int vh;
    private int rowH;

    // нажатия
    private int ptrY;
    private int lastY;
    private boolean ptrView;
    private boolean dragged;
    private int pressedBar = 0;
    private boolean flingStopped = false;
    private final Fling fling = new Fling(this);

    // подрезанные строки считаются один раз, а не в каждом кадре
    private String[] fTitle = new String[0];
    private String[] fLast = new String[0];
    private String[] fBadge = new String[0];
    private Vector fitSrc = null;
    private int fitW = -1;

    ChatsUi(Max app) {
        this.app = app;
        try {
            setFullScreenMode(true);
        } catch (Throwable e) {
        }
    }

    private int lang() {
        return app.ui.lang;
    }

    private String s(int id) {
        return Ui.str(lang(), id);
    }

    private String[] items() {
        return new String[] {s(Ui.S_REFRESH), s(Ui.S_SETTINGS)};
    }

        void setData(Vector titles, Vector lasts, Vector unread) {
        this.titles = titles;
        this.lasts = lasts;
        this.unread = unread;
        this.fitSrc = null;
        if (sel >= titles.size()) {
            sel = Math.max(0, titles.size() - 1);
        }
        repaint();
    }

    void setStatus(String t) {
        toast = t;
        repaint();
    }

    private void layout() {
        w = getWidth();
        h = getHeight();
        barH = Gfx.barH(w, h);
        headH = Gfx.headH(barH);
        vh = h - barH;
        rowH = Ui.F_TITLE_S.getHeight() + Ui.F_SMALL.getHeight() + 14;
    }

    private int maxScroll() {
        return Math.max(0, fTitle.length * rowH - (vh - headH));
    }

    private void ensureVisible() {
        int top = sel * rowH;
        int bot = top + rowH;
        int viewH = vh - headH;
        if (top < scroll) {
            scroll = top;
        }
        if (bot > scroll + viewH) {
            scroll = bot - viewH;
        }
        if (scroll > maxScroll()) {
            scroll = maxScroll();
        }
        if (scroll < 0) {
            scroll = 0;
        }
    }

        /** Подрезает названия и последние сообщения под ширину экрана; пересчёт только при смене данных или ширины. */
    private void ensureFit() {
        if (fitSrc == titles && fitW == w) {
            return;
        }
        Vector t = titles;
        Vector l = lasts;
        Vector u = unread;
        Vector src = t;
        int n = Math.min(t.size(), Math.min(l.size(), u.size()));
        String[] ft = new String[n];
        String[] fl = new String[n];
        String[] fb = new String[n];
        int r = (rowH - 12) / 2;
        int tx = 8 + 2 * r + 10;
        for (int i = 0; i < n; i++) {
            long un = ((Long) u.elementAt(i)).longValue();
            fb[i] = un > 99 ? "99+" : (un > 0 ? String.valueOf(un) : null);
            int badgeW = 0;
            if (fb[i] != null) {
                badgeW = Math.max(Ui.F_SMALL.getHeight() + 4, Ui.F_SMALL.stringWidth(fb[i]) + 10) + 8;
            }
            int tw = w - tx - 8 - badgeW;
            ft[i] = (String) t.elementAt(i);
            fl[i] = Ui.fit(((String) l.elementAt(i)).replace('\n', ' '), Ui.F_SMALL, tw);
        }
        fTitle = ft;
        fLast = fl;
        fBadge = fb;
        fitSrc = src;
        fitW = w;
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
        repaint();
        return ok;
    }

    protected void paint(Graphics g) {
        layout();
        ensureFit();
        if (scroll > maxScroll()) {
            scroll = maxScroll();
        }
        g.setClip(0, 0, w, h);
        g.setColor(Gfx.BG);
        g.fillRect(0, 0, w, h);

        g.setClip(0, headH, w, vh - headH);
        final String[] ft = fTitle;
        final String[] fl = fLast;
        final String[] fb = fBadge;
        int n = ft.length;
        if (n == 0) {
            g.setFont(Ui.F_MED);
            g.setColor(Gfx.GREY);
            g.drawString(s(Ui.S_NOCHATS), w / 2, headH + (vh - headH) / 2, Graphics.TOP | Graphics.HCENTER);
        }
        int r = (rowH - 12) / 2;
        int tx = 8 + 2 * r + 10;
        int first = Math.max(0, scroll / rowH);
        int lastRow = Math.min(n - 1, (scroll + vh - headH) / rowH);
        for (int i = first; i <= lastRow; i++) {
            int y = headH + i * rowH - scroll;
            if (i == sel) {
                g.setColor(0x3A3760);
                g.fillRect(0, y, w, rowH);
            }
            Gfx.avatar(g, 8 + r, y + rowH / 2, r, ft[i]);
            int badgeW = 0;
            if (fb[i] != null) {
                badgeW = Math.max(Ui.F_SMALL.getHeight() + 4, Ui.F_SMALL.stringWidth(fb[i]) + 10);
                int bh = Ui.F_SMALL.getHeight() + 2;
                int bx = w - 8 - badgeW;
                int by = y + (rowH - bh) / 2;
                g.setColor(Gfx.MINE);
                g.fillRoundRect(bx, by, badgeW, bh, bh, bh);
                g.setFont(Ui.F_SMALL);
                g.setColor(Gfx.WHITE);
                g.drawString(fb[i], bx + badgeW / 2, by + 1, Graphics.TOP | Graphics.HCENTER);
                badgeW += 8;
            }
            int tw = w - tx - 8 - badgeW;
            g.setFont(Ui.F_TITLE_S);
            g.setColor(Gfx.WHITE);
            g.drawString(Ui.fit(ft[i], Ui.F_TITLE_S, tw), tx, y + 5, Graphics.TOP | Graphics.LEFT);
            g.setFont(Ui.F_SMALL);
            g.setColor(Gfx.GREY);
            g.drawString(fl[i], tx, y + 5 + Ui.F_TITLE_S.getHeight() + 3, Graphics.TOP | Graphics.LEFT);
            g.setColor(0x383838);
            g.drawLine(tx, y + rowH - 1, w - 1, y + rowH - 1);
        }

        g.setClip(0, 0, w, h);
        Gfx.head(g, w, headH);
        g.setFont(Ui.F_TITLE_S);
        g.setColor(Gfx.WHITE);
        g.drawString(s(Ui.S_CHATS), 10, (headH - Ui.F_TITLE_S.getHeight()) / 2, Graphics.TOP | Graphics.LEFT);
        if (toast != null) {
            Gfx.toast(g, w, vh, toast);
        }
        if (menuOpen) {
            Gfx.menu(g, w, vh, items(), menuSel);
        }
        Gfx.bar(g, w, vh, barH, menuOpen ? "OK" : s(Ui.S_OPTIONS), menuOpen ? s(Ui.S_BACK) : s(Ui.S_EXIT),
                pressedBar);
    }

    private void menuAct(int i) {
        menuOpen = false;
        if (i == 0) {
            app.refreshChats();
        } else if (i == 1) {
            app.openSettings();
        }
        repaint();
    }

    protected void keyPressed(int code) {
        int ga = 0;
        try {
            ga = getGameAction(code);
        } catch (IllegalArgumentException e) {
        }
        if (code == -7 || code == -22) {
            if (menuOpen) {
                menuOpen = false;
            } else {
                app.exitApp();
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
                menuSel = Math.min(items().length - 1, menuSel + 1);
            } else if (ga == Canvas.FIRE) {
                menuAct(menuSel);
            } else {
                menuOpen = false;
            }
        } else if (ga == Canvas.UP) {
            sel = Math.max(0, sel - 1);
            ensureVisible();
        } else if (ga == Canvas.DOWN) {
            sel = Math.min(fTitle.length - 1, sel + 1);
            ensureVisible();
        } else if (ga == Canvas.FIRE) {
            app.openChat(sel);
        }
        repaint();
    }

        protected void pointerPressed(int x, int y) {
        ptrY = y;
        lastY = y;
        dragged = false;
        ptrView = y < vh;
        pressedBar = ptrView ? 0 : (x < w / 2 ? 1 : 2);
        flingStopped = fling.down(y);
        repaint();
    }

        protected void pointerDragged(int x, int y) {
        if (!ptrView || menuOpen) {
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
        if (y >= headH) {
            int i = (y - headH + scroll) / rowH;
            if (i >= 0 && i < fTitle.length) {
                sel = i;
                app.openChat(i);
            }
        }
        repaint();
    }
}
