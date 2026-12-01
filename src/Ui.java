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
 * Экран входа на Canvas: приветствие с анимацией, выбор языка, поля, нижняя панель кнопок.
 * Один длинный прокручиваемый лист: «Далее» плавно прокручивает от приветствия к форме.
 * Логотип - иконка приложения /icon.png (если её не удалось загрузить, рисуется заглушка).
 */
final class Ui extends Canvas implements Runnable {

    // Элементы листа (порядок = порядок на экране)
    static final int E_LANG = 0;
    static final int E_PROXY = 1;
    static final int E_KEY = 2;
    static final int E_DEV = 3;
    static final int E_TOK = 4;
    static final int E_LOGIN = 5;
    static final int E_N = 6;

    // Номера строк в TXT. Подпись поля e = строка e + 1.
    static final int S_TITLE = 0;
    static final int S_LOGIN = 6;
    static final int S_NEXT = 7;
    static final int S_EXIT = 8;
    static final int S_HELP1 = 9;
    static final int S_HELP2 = 10;
    static final int S_HELP3 = 11;
    static final int S_FILL = 12;
    static final int S_CONN = 13;
    static final int S_CANCEL = 14;
    static final int S_CHATS = 15;
    static final int S_OPTIONS = 16;
    static final int S_BACK = 17;
    static final int S_SEND = 18;
    static final int S_REFRESH = 19;
    static final int S_SETTINGS = 20;
    static final int S_LOGOUT = 21;
    static final int S_MSGHINT = 22;
    static final int S_NOMSG = 23;
    static final int S_SENDING = 24;
    static final int S_NOCHATS = 25;
    static final int S_LOADING = 26;

    static final String[][] TXT = {
        {"Welcome to J2MIN!", "Choose your language", "Enter proxy address", "Enter your App Key",
         "Enter your Device ID", "Enter your Authorization Token", "Login", "Next", "Exit",
         "Have a problem logging-in? Visit ", "this", " page.",
         "Fill in the required fields", "Connecting...", "Cancel",
         "Chats", "Options", "Back", "Send", "Refresh", "Settings", "Log out", "Message",
         "No messages yet", "Sending...", "No chats", "Loading..."},
        {"Добро пожаловать в J2MIN!",
         "Выберите язык",
         "Адрес прокси",
         "Ваш App Key",
         "Ваш Device ID",
         "Ваш токен авторизации",
         "Войти", "Далее", "Выход",
         "Проблемы со входом? Откройте ",
         "эту", " страницу.",
         "Заполните обязательные поля",
         "Подключение...", "Отмена",
         "Чаты", "Функции", "Назад", "Отправить", "Обновить", "Настройки", "Выйти из аккаунта", "Сообщение",
         "Сообщений пока нет", "Отправка...", "Нет чатов", "Загрузка..."}
    };
    static final String[] LANGS = {"English", "Русский"};

    static final boolean[] REQ = {false, false, true, true, true, false};
    static final boolean[] HELP = {false, true, true, true, true, false};
    static final int BG = 0x2B2B2B;
    static final int WHITE = 0xFFFFFF;
    static final int BLUE = 0x7A6CFF;
    static final int RED = 0xFF3B30;
    static final int GREY = 0x7A7A7A;

    // Тайминг вступления, мс
    static final int LOGO_AT = 250;
    static final int LOGO_DUR = 900;
    static final int TITLE_AT = 1050;
    static final int TITLE_DUR = 450;
    static final int ACTIVE_AT = 1600;
    static final int SCROLL_MS = 420;

    static final Font F_SMALL = Font.getFont(Font.FACE_SYSTEM, Font.STYLE_PLAIN, Font.SIZE_SMALL);
    static final Font F_MED = Font.getFont(Font.FACE_SYSTEM, Font.STYLE_PLAIN, Font.SIZE_MEDIUM);
    static final Font F_BAR = Font.getFont(Font.FACE_SYSTEM, Font.STYLE_BOLD, Font.SIZE_LARGE);
    static final Font F_TITLE = Font.getFont(Font.FACE_SYSTEM, Font.STYLE_BOLD, Font.SIZE_LARGE);
    static final Font F_TITLE_S = Font.getFont(Font.FACE_SYSTEM, Font.STYLE_BOLD, Font.SIZE_MEDIUM);

    private final Max app;
    int lang;
    String proxy;
    String appKey;
    String deviceId;
    String token;

    long t0 = System.currentTimeMillis();
    private int focus = E_LANG;
    private boolean langOpen = false;
    private int langHover = 0;
    private boolean menuOpen = false; // меню «Функции», когда вход уже выполнен
    private int menuSel = 0;
    private boolean wantForm = false; // открыть на форме, как только посчитается раскладка

    private int scroll = 0;
    private int scrollFrom = 0;
    private int scrollTo = 0;
    private long scrollT0 = 0;
    private boolean scrolling = false;

    private String toast = null;
    private long toastUntil = 0;

    // Фоновая анимация
    private final Object lock = new Object();
    private boolean alive = false;
    private Thread thread = null;

    // Геометрия текущего кадра
    private int w = 0;
    private int h = 0;
    private int vh = 0;
    private int barH = 0;
    private int fx = 0;
    private int fw = 0;
    private float sc = 1f;
    private int[] fade = null;
    private int fadeW = 0;
    private int fadeH = 0;
    private int[] etop = new int[E_N]; // верх элемента в координатах листа
    private int[] ehgt = new int[E_N];
    private int docH = 0;
    private int helpTop = 0;
    private int lineH = 0;
    private int langCw = 0; // ширина квадрата со стрелкой
    private int logoMax = 0;
    private int logoTop = 0;
    private int titleCy = 0;
    private Font titleFont = F_TITLE;
    private Vector titleLines = new Vector();
    // Строка со ссылкой, разбитая по словам
    private int helpKey = -1;
    private String[] hWord = new String[40];
    private int[] hCol = new int[40];
    private int[] hX = new int[40];
    private int[] hW = new int[40];
    private int[] hLine = new int[40];
    private int hN = 0;
    private int hLines = 1;
    private Image logoCache = null;
    private int logoCacheSide = 0;

    // Нажатия
    private int ptrX;
    private int ptrY;
    private int lastY;
    private boolean ptrView = false;
    private boolean dragged = false;
    private int pressedBar = 0;

    // Области нажатия, считаются при отрисовке (экранные координаты)
    private final int[] qx = new int[E_N];
    private final int[] qy = new int[E_N];
    private final int[] qw = new int[E_N];
    private final int[] qh = new int[E_N];

    // Логотип из /logo.png
    private int[] logoPx = null;
    private int logoW = 0;
    private int logoH = 0;
    private int[] logoBuf = null;

    Ui(Max app, int lang, String proxy, String appKey, String deviceId, String token) {
        this.app = app;
        this.lang = lang;
        this.proxy = proxy;
        this.appKey = appKey;
        this.deviceId = deviceId;
        this.token = token;
        try {
            setFullScreenMode(true);
        } catch (Throwable e) {
        }
        try {
            Image im = Image.createImage("/icon.png");
            logoW = im.getWidth();
            logoH = im.getHeight();
            logoPx = new int[logoW * logoH];
            im.getRGB(logoPx, 0, logoW, 0, 0, logoW, logoH);
        } catch (Throwable e) {
            logoPx = null;
        }
    }

    // ---------- Строки ----------

    static String str(int lang, int id) {
        return TXT[lang][id];
    }

    private String s(int id) {
        return TXT[lang][id];
    }

    // ---------- Интерфейс для Max ----------

    void setValue(int e, String v) {
        v = v.trim();
        if (e == E_PROXY) {
            proxy = v;
        } else if (e == E_KEY) {
            appKey = v;
        } else if (e == E_DEV) {
            deviceId = v;
        } else if (e == E_TOK) {
            token = v;
        }
        repaint();
    }

    /** Сообщение над нижней панелью. ms = 0: пока не заменят или не уберут (null). */
    void setStatus(String text, int ms) {
        toast = text;
        toastUntil = ms > 0 ? System.currentTimeMillis() + ms : 0;
        kick();
        repaint();
    }

    // ---------- Жизненный цикл экрана и анимация ----------

    protected void showNotify() {
        alive = true;
        if (thread == null || !thread.isAlive()) {
            thread = new Thread(this);
            thread.start();
        } else {
            kick();
        }
    }

    protected void hideNotify() {
        alive = false;
        kick();
    }

    protected void sizeChanged(int nw, int nh) {
        kick();
    }

    private void kick() {
        synchronized (lock) {
            lock.notifyAll();
        }
    }

    private boolean animating() {
        long now = System.currentTimeMillis();
        return now - t0 < ACTIVE_AT + 80 || scrolling || (toastUntil > 0 && now < toastUntil + 80);
    }

    public void run() {
        while (alive) {
            if (animating()) {
                repaint();
                serviceRepaints();
                try {
                    Thread.sleep(40);
                } catch (InterruptedException e) {
                }
            } else {
                synchronized (lock) {
                    if (alive && !animating()) {
                        try {
                            lock.wait(1000);
                        } catch (InterruptedException e) {
                        }
                    }
                }
            }
        }
    }

    private boolean introDone() {
        return System.currentTimeMillis() - t0 >= ACTIVE_AT;
    }

    private void skipIntro() {
        t0 = System.currentTimeMillis() - 100000L;
        repaint();
    }

    // ---------- Геометрия ----------

    private int u(int v) {
        return (int) (v * sc + 0.5f);
    }

    private void layout() {
        w = getWidth();
        h = getHeight();
        sc = Math.min(w / 360f, h / 640f);
        int fhS = F_SMALL.getHeight();
        int fhM = F_MED.getHeight();
        lineH = fhS + 2;
        barH = Math.min((int) (h * 0.095f), F_BAR.getHeight() + u(30));
        barH = Math.max(barH, F_BAR.getHeight() + 6);
        vh = h - barH;
        // ширина полей 70 % экрана, как на макете; на широком экране не больше 250 условных единиц
        fw = Math.min(w * 7 / 10, 560);
        fw = Math.max(fw, Math.min(w - 8, 200));
        fx = (w - fw) / 2;

        // Вертикальная раскладка зависит от размера шрифтов, а не только от масштаба
        int fieldH = Math.max(u(40), fhM + 8);
        int gap = Math.max(u(14), 5);
        int stride = fieldH + 3 + fhS + gap;
        logoMax = u(140);
        logoTop = u(130);
        // Заголовок: на маленьких экранах шрифт поменьше, чтобы не налезал на логотип и селектор
        titleFont = h < 400 ? F_TITLE_S : F_TITLE;
        titleLines = wrap(s(S_TITLE), titleFont, w - 16);
        int titleH = titleLines.size() * titleFont.getHeight();
        int gap2 = Math.max(u(10), 6);
        titleCy = Math.max(u(340), logoTop + logoMax + gap2 + titleH / 2);
        int langLimit = vh - fieldH - 3 - fhS - gap;
        int langTop = Math.min(u(424), langLimit);
        langTop = Math.max(langTop, titleCy + titleH / 2 + gap2);
        for (int e = 0; e < E_N; e++) {
            etop[e] = langTop + e * stride;
            ehgt[e] = fieldH;
        }
        ehgt[E_LOGIN] = fieldH + u(6);
        langCw = fieldH + 4;
        helpTop = etop[E_LOGIN] + ehgt[E_LOGIN] + Math.max(u(26), gap * 2);
        layoutHelp();
        docH = helpTop + hLines * lineH + gap * 2;

        int fh = u(72);
        if (fade == null || fadeW != w || fadeH != fh) {
            fadeW = w;
            fadeH = fh;
            fade = new int[w * fh];
            for (int y = 0; y < fh; y++) {
                int a = 255 - y * 255 / fh;
                a = a * a / 255;
                int px = (a << 24) | BG;
                for (int x = 0; x < w; x++) {
                    fade[y * w + x] = px;
                }
            }
        }
    }

    /** Разбивает «Проблемы со входом? Откройте <эту> страницу.» по словам с переносом по ширине поля. */
    private void layoutHelp() {
        int key = lang * 10000 + fw;
        if (key == helpKey) {
            return;
        }
        helpKey = key;
        hN = 0;
        int x = 0;
        int line = 0;
        int sp = F_SMALL.stringWidth(" ");
        String[] parts = {s(S_HELP1), s(S_HELP2), s(S_HELP3)};
        for (int p = 0; p < parts.length; p++) {
            String t = parts[p].trim();
            int i = 0;
            int n = t.length();
            while (i < n && hN < hWord.length) {
                int j = t.indexOf(' ', i);
                if (j < 0) {
                    j = n;
                }
                if (j > i) {
                    String word = t.substring(i, j);
                    int ww = F_SMALL.stringWidth(word);
                    if (x > 0 && x + ww > fw) {
                        line++;
                        x = 0;
                    }
                    hWord[hN] = word;
                    hCol[hN] = p == 1 ? BLUE : WHITE;
                    hX[hN] = x;
                    hW[hN] = ww;
                    hLine[hN] = line;
                    hN++;
                    x += ww + sp;
                }
                i = j + 1;
            }
        }
        hLines = line + 1;
    }

    private int maxScroll() {
        return Math.max(0, docH - vh);
    }

    private int formScroll() {
        return maxScroll(); // форма прокручена до конца: видны все поля и ссылка
    }

    private boolean formMode() {
        int tgt = scrolling ? scrollTo : scroll;
        return maxScroll() == 0 || tgt > formScroll() / 2;
    }

    private void scrollAnim(int target) {
        if (target < 0) {
            target = 0;
        }
        if (target > maxScroll()) {
            target = maxScroll();
        }
        if (target == (scrolling ? scrollTo : scroll)) {
            return;
        }
        scrollFrom = scroll;
        scrollTo = target;
        scrollT0 = System.currentTimeMillis();
        scrolling = true;
        kick();
        repaint();
    }

    private void stepScroll(long now) {
        if (!scrolling) {
            return;
        }
        float p = (now - scrollT0) / (float) SCROLL_MS;
        if (p >= 1f) {
            scroll = scrollTo;
            scrolling = false;
        } else {
            float q = 1f - p;
            float e = 1f - q * q * q;
            scroll = scrollFrom + (int) ((scrollTo - scrollFrom) * e);
        }
    }

    private void ensureVisible(int e) {
        int top = etop[e];
        int bot = top + ehgt[e] + F_SMALL.getHeight() + 8;
        int cur = scrolling ? scrollTo : scroll;
        int pad = u(10);
        int t = cur;
        if (top - t < pad) {
            t = top - pad;
        }
        if (bot - t > vh - pad) {
            t = bot - vh + pad;
        }
        scrollAnim(t);
    }

    private boolean enabled(int e) {
        // Device ID и токен нужны только в режиме прямого подключения, пока это заглушки
        return e != E_DEV && e != E_TOK;
    }

    // ---------- Рисование ----------

    private static int lerp(int a, int b, int t) {
        int r = ((a >> 16 & 255) * (256 - t) + (b >> 16 & 255) * t) >> 8;
        int g = ((a >> 8 & 255) * (256 - t) + (b >> 8 & 255) * t) >> 8;
        int bl = ((a & 255) * (256 - t) + (b & 255) * t) >> 8;
        return (r << 16) | (g << 8) | bl;
    }

    private static float clamp01(float p) {
        return p < 0f ? 0f : (p > 1f ? 1f : p);
    }

    /** Пружинное появление: перелёт примерно на 20 % и затухающее колебание. */
    static float spring(float p) {
        if (p <= 0f) {
            return 0f;
        }
        if (p >= 1f) {
            return 1f;
        }
        float q = 1f - p;
        return 1f - q * q * q * (float) Math.cos(p * 7.5f);
    }

    protected void paint(Graphics g) {
        layout();
        if (wantForm) {
            scroll = maxScroll();
            wantForm = false;
        }
        long now = System.currentTimeMillis();
        long el = now - t0;
        stepScroll(now);
        if (toast != null && toastUntil > 0 && now > toastUntil) {
            toast = null;
        }

        g.setClip(0, 0, w, h);
        g.setColor(BG);
        g.fillRect(0, 0, w, h);

        g.setClip(0, 0, w, vh);
        drawLogo(g, el);
        drawTitle(g, el);
        if (el >= ACTIVE_AT) {
            drawElements(g);
            drawHelpLine(g);
        }
        g.drawRGB(fade, 0, w, 0, 0, w, fadeH, true);
        if (langOpen) {
            drawLangList(g);
        }

        g.setClip(0, 0, w, h);
        drawToast(g);
        if (menuOpen) {
            Gfx.menu(g, w, vh, items(), menuSel);
        }
        drawBar(g, el >= ACTIVE_AT);
    }

    private void drawLogo(Graphics g, long el) {
        float p = clamp01((el - LOGO_AT) / (float) LOGO_DUR);
        float k = spring(p);
        int side = (int) (logoMax * k);
        if (side < 4) {
            return;
        }
        int cx = w / 2;
        int cy = logoTop + logoMax / 2 - scroll;
        if (cy + side / 2 < 0 || cy - side / 2 > vh) {
            return;
        }
        int x0 = cx - side / 2;
        int y0 = cy - side / 2;
        if (logoPx != null) {
            drawLogoImage(g, x0, y0, side);
            return;
        }
        // Заглушка: скруглённый квадрат с градиентом и буквой m из штрихов
        int r = side * 3 / 10;
        for (int i = 0; i < side; i++) {
            int inset = 0;
            int dy = 0;
            if (i < r) {
                dy = r - i;
            } else if (i >= side - r) {
                dy = i - (side - r) + 1;
            }
            if (dy > 0) {
                int rr = r * r - dy * dy;
                inset = r - (rr > 0 ? (int) Math.sqrt((double) rr) : 0);
            }
            g.setColor(lerp(0x7C5CF6, 0x2FC6B4, i * 256 / side));
            g.drawLine(x0 + inset, y0 + i, x0 + side - 1 - inset, y0 + i);
        }
        g.setColor(0xF2F0FF);
        int t = Math.max(2, side * 9 / 100);
        int ht = t / 2;
        int rad = side * 11 / 100;
        int top = y0 + side * 34 / 100;
        int bottom = y0 + side * 68 / 100;
        int arcY = y0 + side * 43 / 100;
        int s1 = x0 + side * 28 / 100;
        int s2 = x0 + side / 2;
        int s3 = x0 + side * 72 / 100;
        g.fillRect(s1 - ht, top, t, bottom - top);
        g.fillRect(s2 - ht, arcY, t, bottom - arcY);
        g.fillRect(s3 - ht, arcY, t, bottom - arcY);
        for (int a = 0; a <= 16; a++) {
            double ang = Math.PI * a / 16.0;
            int px = (int) (Math.cos(ang) * rad);
            int py = (int) (Math.sin(ang) * rad);
            g.fillRect(s1 + (s2 - s1) / 2 - px - ht, arcY - py - ht, t, t);
            g.fillRect(s2 + (s3 - s2) / 2 - px - ht, arcY - py - ht, t, t);
        }
    }

    /** Масштабирование иконки до side x side с билинейным сглаживанием. */
    private void drawLogoImage(Graphics g, int x0, int y0, int side) {
        boolean fin = side == logoMax;
        if (fin && logoCache != null && logoCacheSide == side) {
            g.drawImage(logoCache, x0, y0, Graphics.TOP | Graphics.LEFT);
            return;
        }
        if (logoBuf == null || logoBuf.length < side * side) {
            logoBuf = new int[side * side];
        }
        int[] xi = new int[side];
        int[] xf = new int[side];
        for (int x = 0; x < side; x++) {
            int sx = ((2 * x + 1) * logoW * 128 / side) - 128;
            if (sx < 0) {
                sx = 0;
            }
            if (sx > (logoW - 1) * 256) {
                sx = (logoW - 1) * 256;
            }
            xi[x] = sx >> 8;
            xf[x] = sx & 255;
        }
        for (int y = 0; y < side; y++) {
            int sy = ((2 * y + 1) * logoH * 128 / side) - 128;
            if (sy < 0) {
                sy = 0;
            }
            if (sy > (logoH - 1) * 256) {
                sy = (logoH - 1) * 256;
            }
            int y0i = sy >> 8;
            int fyy = sy & 255;
            int y1i = y0i + 1 < logoH ? y0i + 1 : y0i;
            for (int x = 0; x < side; x++) {
                int x1i = xi[x] + 1 < logoW ? xi[x] + 1 : xi[x];
                int p00 = logoPx[y0i * logoW + xi[x]];
                int p10 = logoPx[y0i * logoW + x1i];
                int p01 = logoPx[y1i * logoW + xi[x]];
                int p11 = logoPx[y1i * logoW + x1i];
                int fxx = xf[x];
                logoBuf[y * side + x] = (mix(p00 >>> 24, p10 >>> 24, p01 >>> 24, p11 >>> 24, fxx, fyy) << 24)
                        | (mix(p00 >> 16 & 255, p10 >> 16 & 255, p01 >> 16 & 255, p11 >> 16 & 255, fxx, fyy) << 16)
                        | (mix(p00 >> 8 & 255, p10 >> 8 & 255, p01 >> 8 & 255, p11 >> 8 & 255, fxx, fyy) << 8)
                        | mix(p00 & 255, p10 & 255, p01 & 255, p11 & 255, fxx, fyy);
            }
        }
        if (fin) {
            // после анимации держим готовую картинку, чтобы не пересчитывать каждый кадр
            int[] copy = new int[side * side];
            System.arraycopy(logoBuf, 0, copy, 0, side * side);
            logoCache = Image.createRGBImage(copy, side, side, true);
            logoCacheSide = side;
            g.drawImage(logoCache, x0, y0, Graphics.TOP | Graphics.LEFT);
        } else {
            g.drawRGB(logoBuf, 0, side, x0, y0, side, side, true);
        }
    }

    private static int mix(int c00, int c10, int c01, int c11, int fx, int fy) {
        int top = c00 * (256 - fx) + c10 * fx;
        int bot = c01 * (256 - fx) + c11 * fx;
        return (top * (256 - fy) + bot * fy) >> 16;
    }

    private void drawTitle(Graphics g, long el) {
        float p = clamp01((el - TITLE_AT) / (float) TITLE_DUR);
        if (p <= 0f) {
            return;
        }
        Vector lines = titleLines;
        int lh = titleFont.getHeight();
        int top = titleCy - scroll - lines.size() * lh / 2;
        g.setFont(titleFont);
        g.setColor(lerp(BG, WHITE, (int) (p * 256f)));
        for (int i = 0; i < lines.size(); i++) {
            g.drawString((String) lines.elementAt(i), w / 2, top + i * lh, Graphics.TOP | Graphics.HCENTER);
        }
    }

    private void drawElements(Graphics g) {
        for (int e = 0; e < E_N; e++) {
            int top = etop[e] - scroll;
            int hh = ehgt[e];
            qw[e] = 0;
            if (top > vh || top + hh + lineH + 6 < 0) {
                continue;
            }
            boolean on = enabled(e);
            boolean foc = on && focus == e && !langOpen;
            if (e == E_LANG) {
                drawLangBox(g, top, hh, foc);
            } else if (e == E_LOGIN) {
                drawBox(g, fx, top, fw, hh, true, foc);
                g.setFont(F_BAR);
                g.setColor(WHITE);
                g.drawString(s(S_LOGIN), fx + fw / 2, top + (hh - F_BAR.getHeight()) / 2,
                        Graphics.TOP | Graphics.HCENTER);
            } else {
                drawBox(g, fx, top, fw, hh, on, foc);
                String v = e == E_PROXY ? proxy : (e == E_KEY ? appKey : (e == E_DEV ? deviceId : token));
                if (e == E_TOK) {
                    StringBuffer m = new StringBuffer();
                    for (int i = 0; i < v.length() && i < 40; i++) {
                        m.append('*');
                    }
                    v = m.toString();
                }
                if (v.length() > 0) {
                    g.setFont(F_MED);
                    g.setColor(on ? WHITE : GREY);
                    g.drawString(fit(v, F_MED, fw - u(16)), fx + u(8), top + (hh - F_MED.getHeight()) / 2,
                            Graphics.TOP | Graphics.LEFT);
                }
            }
            if (e != E_LOGIN) {
                drawLabel(g, e, fx, top + hh + 3, on);
            }
        }
    }

    private void drawBox(Graphics g, int x, int y, int bw, int bh, boolean on, boolean foc) {
        for (int i = 0; i < bh; i++) {
            int c = lerp(0x434343, 0x2F2F2F, i * 256 / bh);
            if (!on) {
                c = lerp(c, BG, 150);
            }
            g.setColor(c);
            g.drawLine(x, y + i, x + bw - 1, y + i);
        }
        if (foc) {
            g.setColor(BLUE);
            g.drawRect(x, y, bw - 1, bh - 1);
            g.drawRect(x + 1, y + 1, bw - 3, bh - 3);
        }
    }

    private void drawLangBox(Graphics g, int top, int hh, boolean foc) {
        drawBox(g, fx, top, fw, hh, true, false);
        int cw = langCw;
        // квадрат со стрелкой слева
        for (int i = 0; i < hh; i++) {
            g.setColor(lerp(0x4A4A4A, 0x363636, i * 256 / hh));
            g.drawLine(fx, top + i, fx + cw - 1, top + i);
        }
        g.setColor(0x232323);
        g.drawLine(fx + cw, top, fx + cw, top + hh - 1);
        int cx = fx + cw / 2;
        int cy = top + hh / 2;
        int a = u(6);
        g.setColor(0xCFCFCF);
        for (int d = 0; d < 2; d++) {
            g.drawLine(cx - a, cy - a / 2 + d, cx, cy + a / 2 + d);
            g.drawLine(cx, cy + a / 2 + d, cx + a, cy - a / 2 + d);
        }
        g.setFont(F_MED);
        g.setColor(WHITE);
        g.drawString(LANGS[lang], fx + cw + u(10), top + (hh - F_MED.getHeight()) / 2,
                Graphics.TOP | Graphics.LEFT);
        if (foc) {
            g.setColor(BLUE);
            g.drawRect(fx, top, fw - 1, hh - 1);
            g.drawRect(fx + 1, top + 1, fw - 3, hh - 3);
        }
    }

    private void drawLangList(Graphics g) {
        int top = etop[E_LANG] - scroll + ehgt[E_LANG];
        int rh = ehgt[E_LANG];
        for (int i = 0; i < LANGS.length; i++) {
            int y = top + i * rh;
            g.setColor(i == langHover ? 0x55509A : 0x3A3A3A);
            g.fillRect(fx, y, fw, rh);
            g.setColor(0x1E1E1E);
            g.drawRect(fx, y, fw - 1, rh - 1);
            g.setFont(F_MED);
            g.setColor(WHITE);
            g.drawString(LANGS[i], fx + langCw + u(10), y + (rh - F_MED.getHeight()) / 2, Graphics.TOP | Graphics.LEFT);
        }
    }

    private void drawLabel(Graphics g, int e, int x, int y, boolean on) {
        g.setFont(F_SMALL);
        // длинную подпись сокращаем, чтобы вместе с «*» и «(?)» она не вылезала за экран
        int tail = F_SMALL.stringWidth((REQ[e] ? "*" : "") + (HELP[e] ? " (?)" : ""));
        String t = fit(s(e + 1), F_SMALL, w - x - 6 - tail);
        g.setColor(on ? WHITE : GREY);
        g.drawString(t, x, y, Graphics.TOP | Graphics.LEFT);
        int cx = x + F_SMALL.stringWidth(t);
        if (REQ[e]) {
            g.setColor(RED);
            g.drawString("*", cx, y, Graphics.TOP | Graphics.LEFT);
            cx += F_SMALL.stringWidth("*");
        }
        if (HELP[e]) {
            cx += F_SMALL.stringWidth(" ");
            g.setColor(BLUE);
            g.drawString("(?)", cx, y, Graphics.TOP | Graphics.LEFT);
            qx[e] = cx;
            qy[e] = y;
            qw[e] = F_SMALL.stringWidth("(?)");
            qh[e] = F_SMALL.getHeight();
        }
    }

    private void drawHelpLine(Graphics g) {
        g.setFont(F_SMALL);
        for (int i = 0; i < hN; i++) {
            int y = helpTop - scroll + hLine[i] * lineH;
            if (y > vh || y + lineH < 0) {
                continue;
            }
            g.setColor(hCol[i]);
            g.drawString(hWord[i], fx + hX[i], y, Graphics.TOP | Graphics.LEFT);
        }
    }

    private void drawToast(Graphics g) {
        if (toast == null) {
            return;
        }
        g.setFont(F_SMALL);
        int tw = Math.min(w - u(20), F_SMALL.stringWidth(toast) + u(24));
        int th = F_SMALL.getHeight() + u(14);
        int x = (w - tw) / 2;
        int y = vh - th - u(10);
        g.setColor(0x161616);
        g.fillRect(x, y, tw, th);
        g.setColor(0x5A5A5A);
        g.drawRect(x, y, tw - 1, th - 1);
        g.setColor(WHITE);
        g.drawString(fit(toast, F_SMALL, tw - u(16)), w / 2, y + u(7), Graphics.TOP | Graphics.HCENTER);
    }

    private void drawBar(Graphics g, boolean active) {
        int half = w / 2;
        for (int i = 0; i < barH; i++) {
            g.setColor(lerp(0x444444, 0x232323, i * 256 / barH));
            g.drawLine(0, vh + i, w - 1, vh + i);
        }
        if (pressedBar != 0) {
            g.setColor(0x5A5A5A);
            g.fillRect(pressedBar == 1 ? 0 : half, vh, half, barH);
        }
        g.setColor(0x5C5C5C);
        g.drawLine(0, vh, w - 1, vh);
        g.setColor(0x1A1A1A);
        g.drawLine(half, vh + 1, half, h - 1);
        g.setFont(F_BAR);
        int ty = vh + (barH - F_BAR.getHeight()) / 2;
        g.setColor(active ? WHITE : GREY);
        boolean ses = app.sessionActive();
        String left = ses ? (menuOpen ? "OK" : s(S_OPTIONS)) : (formMode() ? s(S_LOGIN) : s(S_NEXT));
        String right = ses ? s(S_BACK) : s(S_EXIT);
        g.drawString(left, Math.max(u(14), 8), ty, Graphics.TOP | Graphics.LEFT);
        g.setColor(WHITE);
        g.drawString(right, w - Math.max(u(14), 8), ty, Graphics.TOP | Graphics.RIGHT);
    }

    // ---------- Текст ----------

    static Vector wrap(String s, Font f, int maxW) {
        Vector out = new Vector();
        StringBuffer cur = new StringBuffer();
        int i = 0;
        int n = s.length();
        while (i <= n) {
            int j = s.indexOf(' ', i);
            if (j < 0) {
                j = n;
            }
            String word = s.substring(i, j);
            if (cur.length() > 0 && f.stringWidth(cur.toString() + " " + word) > maxW) {
                out.addElement(cur.toString());
                cur.setLength(0);
                cur.append(word);
            } else {
                if (cur.length() > 0) {
                    cur.append(' ');
                }
                cur.append(word);
            }
            i = j + 1;
        }
        if (cur.length() > 0) {
            out.addElement(cur.toString());
        }
        return out;
    }

        static String fit(String s, Font f, int maxW) {
        if (f.stringWidth(s) <= maxW) {
            return s;
        }
        int lo = 0;
        int hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >> 1;
            if (f.stringWidth(s.substring(0, mid) + "..") <= maxW) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return s.substring(0, Math.max(1, lo)) + "..";
    }

    // ---------- Управление ----------

    /** Открыть сразу на форме: настройки вызваны из списка чатов. */
    void showForm() {
        skipIntro();
        langOpen = false;
        menuOpen = false;
        scrolling = false;
        scroll = maxScroll();
        wantForm = true;
        focus = E_PROXY;
        repaint();
    }

    private String[] items() {
        return new String[] {s(S_LOGIN), s(S_LOGOUT)};
    }

    private void menuAct(int i) {
        menuOpen = false;
        if (i == 0) {
            doLogin();
        } else if (i == 1) {
            app.logout();
        }
        repaint();
    }

    /** Правая кнопка: закрыть меню, вернуться в список чатов (если вошли) или выйти. */
    private void rightSoft() {
        if (menuOpen) {
            menuOpen = false;
        } else if (app.sessionActive()) {
            app.backFromSettings();
        } else {
            app.exitApp();
        }
        repaint();
    }

    private void leftSoft() {
        if (app.sessionActive()) {
            if (menuOpen) {
                menuAct(menuSel);
            } else {
                menuOpen = true;
                menuSel = 0;
                langOpen = false;
                repaint();
            }
            return;
        }
        if (!introDone()) {
            skipIntro();
            return;
        }
        if (!formMode()) {
            focus = E_PROXY;
            scrollAnim(formScroll());
        } else {
            doLogin();
        }
    }

    private void doLogin() {
        if (proxy.trim().length() == 0 || appKey.trim().length() == 0) {
            setStatus(s(S_FILL), 2500);
            return;
        }
        app.login();
    }

    private void chooseLang(int i) {
        if (i >= 0 && i < LANGS.length) {
            lang = i;
            app.saveSettings();
        }
        langOpen = false;
        repaint();
    }

    private void activate(int e) {
        if (e == E_LANG) {
            langOpen = true;
            langHover = lang;
        } else if (e == E_LOGIN) {
            doLogin();
        } else if (enabled(e)) {
            app.editField(e);
        }
        repaint();
    }

    private int step(int from, int dir) {
        int e = from + dir;
        while (e >= 0 && e < E_N) {
            if (enabled(e)) {
                return e;
            }
            e += dir;
        }
        return from;
    }

    protected void keyPressed(int code) {
        if (code == -7 || code == -22) {
            rightSoft();
            return;
        }
        if (!introDone()) {
            skipIntro();
            return;
        }
        if (code == -6 || code == -21) {
            leftSoft();
            return;
        }
        if (code == Canvas.KEY_STAR) {
            app.showDiag();
            return;
        }
        int ga = 0;
        try {
            ga = getGameAction(code);
        } catch (IllegalArgumentException e) {
        }
        if (menuOpen) {
            if (ga == Canvas.UP) {
                menuSel = Math.max(0, menuSel - 1);
            } else if (ga == Canvas.DOWN) {
                menuSel = Math.min(items().length - 1, menuSel + 1);
            } else if (ga == Canvas.FIRE) {
                menuAct(menuSel);
            } else {
                menuOpen = false;
            }
            repaint();
            return;
        }
        if (langOpen) {
            if (ga == Canvas.UP) {
                langHover = Math.max(0, langHover - 1);
            } else if (ga == Canvas.DOWN) {
                langHover = Math.min(LANGS.length - 1, langHover + 1);
            } else if (ga == Canvas.FIRE) {
                chooseLang(langHover);
            } else {
                langOpen = false;
            }
            repaint();
            return;
        }
        if (ga == Canvas.UP) {
            if (focus == E_LANG) {
                scrollAnim(0);
            } else {
                focus = step(focus, -1);
                ensureVisible(focus);
            }
        } else if (ga == Canvas.DOWN) {
            focus = step(focus, 1);
            ensureVisible(focus);
        } else if (ga == Canvas.FIRE) {
            activate(focus);
        }
        repaint();
    }

    protected void pointerPressed(int x, int y) {
        ptrX = x;
        ptrY = y;
        lastY = y;
        dragged = false;
        ptrView = y < vh;
        pressedBar = 0;
        if (!ptrView) {
            pressedBar = x < w / 2 ? 1 : 2;
        }
        repaint();
    }

    protected void pointerDragged(int x, int y) {
        if (!ptrView || menuOpen) {
            return;
        }
        if (!dragged && Math.abs(y - ptrY) > u(8)) {
            dragged = true;
            langOpen = false;
        }
        if (dragged) {
            scrolling = false;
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
                if (bar == 1) {
                    leftSoft();
                } else {
                    rightSoft();
                }
            }
            repaint();
            return;
        }
        if (!dragged && ptrView) {
            tap(x, y);
        }
        // Если закончили тянуть между экранами, довести до ближайшего положения
        if (dragged) {
            int fs = formScroll();
            scrollAnim(scroll > fs / 2 ? fs : 0);
        }
        repaint();
    }

    private static boolean hit(int rx, int ry, int rw, int rh, int x, int y, int pad) {
        return rw > 0 && x >= rx - pad && x < rx + rw + pad && y >= ry - pad && y < ry + rh + pad;
    }

    private void tap(int x, int y) {
        if (!introDone()) {
            skipIntro();
            return;
        }
        if (menuOpen) {
            int i = Gfx.menuHit(w, vh, items(), x, y);
            if (i >= 0) {
                menuAct(i);
            } else {
                menuOpen = false;
            }
            return;
        }
        if (langOpen) {
            int top = etop[E_LANG] - scroll + ehgt[E_LANG];
            int rh = ehgt[E_LANG];
            if (x >= fx && x < fx + fw && y >= top && y < top + rh * LANGS.length) {
                chooseLang((y - top) / rh);
            } else {
                langOpen = false;
            }
            return;
        }
        int pad = u(8);
        for (int e = 0; e < E_N; e++) {
            if (HELP[e] && hit(qx[e], qy[e], qw[e], qh[e], x, y, pad)) {
                app.openUrl(Max.HELP_URLS[e]);
                return;
            }
        }
        for (int i = 0; i < hN; i++) {
            if (hCol[i] == BLUE
                    && hit(fx + hX[i], helpTop - scroll + hLine[i] * lineH, hW[i], lineH, x, y, pad)) {
                app.openUrl(Max.PROBLEM_URL);
                return;
            }
        }
        for (int e = 0; e < E_N; e++) {
            int top = etop[e] - scroll;
            if (enabled(e) && x >= fx && x < fx + fw && y >= top && y < top + ehgt[e]) {
                focus = e;
                activate(e);
                return;
            }
        }
    }
}
