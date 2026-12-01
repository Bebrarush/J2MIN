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
 * Клиент мессенджера MAX для J2ME (CLDC 1.1 / MIDP 2.0).
 * Телефон ходит по HTTPS в прокси (Cloudflare Worker), прокси держит сессию с MAX.
 * Экраны: вход (Ui), список чатов (ChatsUi), переписка (ChatUi) - всё на своём Canvas.
 */
public class Max extends MIDlet implements CommandListener {

    // ===== НАСТРОЙКИ: значения по умолчанию для полей входа (оставь пустыми, адрес и ключ вводятся на экране входа) =====
    static final String DEFAULT_URL = "";
    static final String DEFAULT_KEY = "";
    // Ссылки для значков (?) у полей 1..4 (прокси, App Key, Device ID, токен) и для "this page". Пока пусто.
    static final String[] HELP_URLS = {"", "", "", "", "", ""};
    static final String PROBLEM_URL = "";
    // ==============================================================================================================

    // Рабочие значения, которые берёт Http (заполняются при входе)
    static String baseUrl = DEFAULT_URL;
    static String appKey = DEFAULT_KEY;

    private static final int T_CONNECT = 1;
    private static final int T_CHATS = 2;
    private static final int T_HISTORY = 3;
    private static final int T_DIAG = 4;
    private static final int T_SEND = 5;
    private static final int T_POLL = 6;   // автообновление открытого чата
    private static final int T_OLDER = 7;  // подгрузка старых сообщений
    static final int PAGE = 30;            // сообщений за один запрос истории

    private static final int EDIT_DRAFT = 100; // системное окно ввода открыто для текста сообщения

    private Display display;
    Ui ui;
    ChatsUi chats;
    ChatUi chat;
    private Form home; // служебная форма: диагностика (на экране входа клавиша *)
    private StringItem statusItem;
    private StringBuffer logBuf = new StringBuffer();
    private Vector chatIds = new Vector();
    private Vector chatTitles = new Vector();
    private boolean busy = false;
    private Task current = null; // задача, которой принадлежит busy; отменённая задача перестаёт быть текущей
    private boolean sending = false;

    // Запомненный вход и открытая переписка
    private boolean loggedIn = false;
    private String myName = "";
    private int histIdx = -1;
    private long histChat = 0;
    private long markedReadThrough = 0;
    private String markedReadId = "";
    private boolean chatMarkedRead = false;
    private String readErrorId = "";
    private String readStatus = null;
    private String histTitle = "";
    private String pendingText = null;

    // Сохранённые настройки
    private int cfgLang = 0;
    private String cfgProxy = DEFAULT_URL;
    private String cfgKey = DEFAULT_KEY;
    private String cfgDev = "";
    private String cfgTok = "";

    private TextBox textBox;
    private int editing;
    private Command tbOk;
    private Command tbCancel;

    private Command cmdConnect = new Command("Подключить", Command.OK, 1);
    private Command cmdBack = new Command("Назад", Command.BACK, 1);
    private Command cmdDiag = new Command("Диагностика", Command.SCREEN, 3);

    // ---------- Жизненный цикл ----------

    protected void startApp() {
        if (ui == null) {
            display = Display.getDisplay(this);
            loadSettings();

            home = new Form("Max v1.0.0");
            statusItem = new StringItem("", "Диагностика сети: команда «Диагностика»");
            home.append(statusItem);
            home.addCommand(cmdConnect);
            home.addCommand(cmdDiag);
            home.addCommand(cmdBack);
            home.setCommandListener(this);

            ui = new Ui(this, cfgLang, cfgProxy, cfgKey, cfgDev, cfgTok);
            display.setCurrent(ui);

            // Запомненный вход: сразу подключаемся, на экране входа ничего нажимать не нужно
            if (loggedIn && cfgProxy.trim().length() > 0 && cfgKey.trim().length() > 0) {
                baseUrl = normUrl(cfgProxy);
                appKey = cfgKey.trim();
                ui.setStatus(Ui.str(ui.lang, Ui.S_CONN), 0);
                startTask(T_CONNECT, 0);
            }
        }
    }

    protected void pauseApp() {
    }

    protected void destroyApp(boolean unconditional) {
        saveSettings();
    }

        void exitApp() {
        Http.abort();
        destroyApp(false);
        notifyDestroyed();
    }

    // ---------- Настройки ----------

    private void loadSettings() {
        String loc = System.getProperty("microedition.locale");
        if (loc != null && loc.toLowerCase().startsWith("ru")) {
            cfgLang = 1;
        }
        RecordStore rs = null;
        try {
            rs = RecordStore.openRecordStore("maxcfg", true);
            if (rs.getNumRecords() > 0) {
                DataInputStream in = new DataInputStream(new ByteArrayInputStream(rs.getRecord(1)));
                int l = in.readInt();
                String p = in.readUTF();
                String k = in.readUTF();
                String d = in.readUTF();
                String t = in.readUTF();
                cfgLang = l;
                cfgProxy = p;
                cfgKey = k;
                cfgDev = d;
                cfgTok = t;
                try {
                    loggedIn = in.readBoolean();
                } catch (IOException e) {
                    loggedIn = false; // старая запись без этого поля
                }
            }
        } catch (Exception e) {
        } finally {
            closeStore(rs);
        }
    }

    void saveSettings() {
        if (ui == null) {
            return;
        }
        RecordStore rs = null;
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(bo);
            o.writeInt(ui.lang);
            o.writeUTF(ui.proxy);
            o.writeUTF(ui.appKey);
            o.writeUTF(ui.deviceId);
            o.writeUTF(ui.token);
            o.writeBoolean(loggedIn);
            byte[] b = bo.toByteArray();
            rs = RecordStore.openRecordStore("maxcfg", true);
            if (rs.getNumRecords() > 0) {
                rs.setRecord(1, b, 0, b.length);
            } else {
                rs.addRecord(b, 0, b.length);
            }
        } catch (Exception e) {
        } finally {
            closeStore(rs);
        }
    }

    private static void closeStore(RecordStore rs) {
        if (rs != null) {
            try {
                rs.closeRecordStore();
            } catch (Exception e) {
            }
        }
    }

    // ---------- Действия с экранов ----------

    /** Кнопка «Войти»: запоминаем настройки и запускаем подключение. */
    void login() {
        saveSettings();
        baseUrl = normUrl(ui.proxy);
        appKey = ui.appKey.trim();
        if (busy) {
            return;
        }
        ui.setStatus(Ui.str(ui.lang, Ui.S_CONN), 0);
        startTask(T_CONNECT, 0);
    }

    void showDiag() {
        display.setCurrent(home);
    }

    /** Из списка чатов на экран входа (настройки). */
    void openSettings() {
        ui.showForm();
        display.setCurrent(ui);
    }

    /** Есть ли активный вход: список чатов уже загружен. */
    boolean sessionActive() {
        return loggedIn && chats != null;
    }

    /** С экрана настроек обратно в список чатов. */
    void backFromSettings() {
        if (chats != null) {
            display.setCurrent(chats);
        }
    }

    /** Автообновление: тихо подгружаем свежие сообщения открытого чата. */
    void pollChat() {
        if (busy || chat == null || histChat == 0 || display.getCurrent() != chat) {
            return;
        }
        startTask(T_POLL, histIdx);
    }

    /** Подгрузка более старых сообщений. true, если загрузка началась. */
    boolean loadOlder() {
        if (busy || chat == null || histChat == 0) {
            return false;
        }
        if (!startTask(T_OLDER, histIdx)) {
            return false;
        }
        chat.setStatus(Ui.str(ui.lang, Ui.S_LOADING));
        return true;
    }

    /** Выход из аккаунта: забываем запомненный вход, поля на экране входа остаются заполненными. */
    void logout() {
        loggedIn = false;
        saveSettings();
        chats = null;
        chat = null;
        chatIds = new Vector();
        chatTitles = new Vector();
        display.setCurrent(ui);
    }

    void refreshChats() {
        startTask(T_CHATS, 0);
    }

    void refreshHistory() {
        startTask(T_HISTORY, histIdx);
    }

        void backToChats() {
        cancelLoad();
        if (chats != null) {
            display.setCurrent(chats);
            refreshChats();
        } else {
            display.setCurrent(ui);
        }
    }

    /** Выход из чата во время загрузки: отменяем загрузку и рвём соединение, чтобы экран не зависал. */
    void cancelLoad() {
        if (sending) {
            return; // отправку не обрываем
        }
        synchronized (this) {
            current = null;
            busy = false;
        }
        Http.abort();
    }

    /** Открыть переписку: сразу показываем экран чата, история подгружается в фоне. */
    void openChat(int idx) {
        if (busy || idx < 0 || idx >= chatIds.size()) {
            return;
        }
        histIdx = idx;
        histChat = ((Long) chatIds.elementAt(idx)).longValue();
        markedReadThrough = 0;
        markedReadId = "";
        chatMarkedRead = false;
        readErrorId = "";
        readStatus = null;
        histTitle = (String) chatTitles.elementAt(idx);
        if (chat == null) {
            chat = new ChatUi(this);
        }
        chat.open(histTitle);
        display.setCurrent(chat);
        chat.setStatus(Ui.str(ui.lang, Ui.S_LOADING));
        startTask(T_HISTORY, idx);
    }

    void sendMessage(String text) {
        if (busy) {
            return;
        }
        pendingText = text;
        startTask(T_SEND, histIdx);
    }

    void openUrl(String url) {
        if (url == null || url.length() == 0) {
            return;
        }
        try {
            platformRequest(url);
        } catch (Exception e) {
        }
    }

    /** Системное окно ввода для поля экрана входа. */
    void editField(int e) {
        String cur;
        int max = 128;
        int cons = TextField.ANY;
        if (e == Ui.E_PROXY) {
            cur = ui.proxy;
            max = 200;
            cons = TextField.URL;
        } else if (e == Ui.E_KEY) {
            cur = ui.appKey;
        } else if (e == Ui.E_DEV) {
            cur = ui.deviceId;
        } else {
            cur = ui.token;
            max = 1024;
        }
        openTextBox(Ui.str(ui.lang, e + 1), cur, max, cons, e);
    }

    /** Системное окно ввода для текста сообщения. */
    void editDraft(String cur) {
        openTextBox(Ui.str(ui.lang, Ui.S_MSGHINT), cur, 1000, TextField.ANY, EDIT_DRAFT);
    }

    private void openTextBox(String title, String cur, int max, int cons, int what) {
        textBox = new TextBox(title, cur, max, cons);
        tbOk = new Command("OK", Command.OK, 1);
        tbCancel = new Command(Ui.str(ui.lang, Ui.S_CANCEL), Command.CANCEL, 2);
        textBox.addCommand(tbOk);
        textBox.addCommand(tbCancel);
        textBox.setCommandListener(this);
        editing = what;
        display.setCurrent(textBox);
    }

    static String normUrl(String s) {
        s = s.trim();
        if (s.length() == 0) {
            return s;
        }
        if (!(s.startsWith("http://") || s.startsWith("https://"))) {
            s = "https://" + s;
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    // ---------- Команды (системное окно ввода и служебная форма) ----------

    public void commandAction(Command c, Displayable d) {
        if (d == textBox) {
            boolean draft = editing == EDIT_DRAFT;
            if (c == tbOk) {
                if (draft) {
                    if (chat != null) {
                        chat.setDraft(textBox.getString());
                    }
                } else {
                    ui.setValue(editing, textBox.getString());
                    saveSettings();
                }
            }
            textBox = null;
            if (draft && chat != null) {
                display.setCurrent(chat);
            } else {
                display.setCurrent(ui);
            }
            return;
        }
        if (c == cmdConnect) {
            startTask(T_CONNECT, 0);
        } else if (c == cmdDiag) {
            startTask(T_DIAG, 0);
        } else if (c == cmdBack) {
            display.setCurrent(ui);
        }
    }

    // ---------- Фоновые задачи ----------

    private synchronized boolean begin(Task t) {
        if (busy) {
            return false;
        }
        busy = true;
        current = t;
        return true;
    }

    private synchronized void end(Task t) {
        if (current == t) {
            busy = false;
            current = null;
        }
    }

    private synchronized boolean alive(Task t) {
        return current == t;
    }

    private boolean startTask(int kind, int arg) {
        Task t = new Task(kind, arg);
        if (!begin(t)) {
            return false;
        }
        new Thread(t).start();
        return true;
    }

    private class Task implements Runnable {
        private int kind;
        private int arg;

        Task(int kind, int arg) {
            this.kind = kind;
            this.arg = arg;
        }

        public void run() {
            try {
                if (kind == T_CONNECT) {
                    doConnect();
                } else if (kind == T_CHATS) {
                    doChats();
                } else if (kind == T_HISTORY) {
                    doHistory(arg, this);
                } else if (kind == T_POLL) {
                    doPoll(arg, this);
                } else if (kind == T_OLDER) {
                    doOlder(arg, this);
                } else if (kind == T_SEND) {
                    doSend(this);
                } else if (kind == T_DIAG) {
                    doDiag();
                }
            } catch (Exception e) {
                if (alive(this) && kind != T_POLL) {
                    String msg = String.valueOf(e);
                    log("Ошибка: " + msg);
                    Displayable back = ui;
                    if (kind == T_DIAG) {
                        back = home;
                    } else if ((kind == T_SEND || kind == T_OLDER) && chat != null) {
                        back = chat;
                    } else if ((kind == T_HISTORY || kind == T_CHATS) && chats != null) {
                        back = chats;
                    }
                    showError(msg, back);
                }
            } finally {
                if (kind == T_OLDER && chat != null) {
                    chat.olderDone();
                }
                if (alive(this) && kind != T_POLL) {
                    status(kind == T_HISTORY ? readStatus : null);
                    readStatus = null;
                }
                end(this);
            }
        }
    }

    private static String prop(String key) {
        String v = System.getProperty(key);
        return v == null ? "?" : v;
    }

    private void doDiag() {
        logBuf = new StringBuffer();
        log("Диагностика сети");
        log("платформа: " + prop("microedition.platform"));
        String plain = baseUrl.startsWith("https://") ? "http://" + baseUrl.substring(8) : baseUrl;
        log("0а) example.com, обычный вызов...");
        log("   " + Http.probe("http://example.com/", 20000, false));
        log("0б) example.com, как у Omega...");
        log("   " + Http.probe("http://example.com/", 20000, true));
        log("1) наш адрес, http, как у Omega...");
        log("   " + Http.probe(plain + "/ping", 20000, true));
        log("2) наш адрес, https, как у Omega...");
        log("   " + Http.probe(baseUrl + "/ping", 20000, true));
        log("Готово");
    }

    private void doConnect() throws IOException {
        logBuf = new StringBuffer();
        log("1/3 Связь с прокси...");
        String pong = Http.get("/ping");
        if (!pong.trim().equals("pong")) {
            throw new IOException("прокси ответил: " + Http.cut(pong, 60));
        }
        log("OK (TLS и ключ в порядке)");

        log("2/3 Вход в MAX (до 15 с)...");
        Object st = Json.parse(Http.get("/status"));
        String err = Json.getString(st, "e");
        if (err != null) {
            throw new IOException(err);
        }
        String name = Json.getString(st, "name");
        myName = name == null ? "" : name;
        loggedIn = true;
        saveSettings();
        log("OK, аккаунт: " + (myName.length() == 0 ? "?" : myName)
                + ", чатов: " + Json.getLong(st, "chats"));

        log("3/3 Загружаю чаты...");
        doChats();
    }

    private void doChats() throws IOException {
        Object o = Json.parse(Http.get("/chats"));
        if (!(o instanceof Vector)) {
            String err = Json.getString(o, "e");
            throw new IOException(err != null ? err : "неожиданный ответ /chats");
        }
        Vector arr = (Vector) o;

        Vector ids = new Vector();
        Vector titles = new Vector();
        Vector lasts = new Vector();
        Vector unread = new Vector();
        for (int i = 0; i < arr.size(); i++) {
            Object c = arr.elementAt(i);
            String title = Json.getString(c, "t");
            if (title == null || title.length() == 0) {
                title = "?";
            }
            String last = Json.getString(c, "l");
            ids.addElement(new Long(Json.getLong(c, "i")));
            titles.addElement(title);
            lasts.addElement(last == null ? "" : last);
            unread.addElement(new Long(Json.getLong(c, "n")));
        }
        chatIds = ids;
        chatTitles = titles;
        if (chats == null) {
            chats = new ChatsUi(this);
        }
        chats.setData(titles, lasts, unread);
        log("Чатов: " + arr.size());
        display.setCurrent(chats);
    }

    private void doHistory(int idx, Task t) throws IOException {
        if (idx < 0 || idx >= chatIds.size() || chat == null) {
            return;
        }
        long id = ((Long) chatIds.elementAt(idx)).longValue();
        Vector msgs = fetchMsgs(id, PAGE, 0);
        if (!alive(t)) {
            return; // из чата уже вышли
        }
        chat.setMessages(msgs, msgs.size() >= PAGE);
        markMessagesRead(id, msgs);
    }

    /** Автообновление: свежие сообщения подмешиваются к тому, что уже на экране. */
    private void doPoll(int idx, Task t) throws IOException {
        if (idx < 0 || idx >= chatIds.size() || chat == null) {
            return;
        }
        long id = ((Long) chatIds.elementAt(idx)).longValue();
        Vector msgs = fetchMsgs(id, 15, 0);
        if (!alive(t) || chat == null) {
            return;
        }
        boolean atBottom = chat.isAtBottom();
        chat.mergeLatest(msgs);
        if (atBottom) {
            markMessagesRead(id, msgs);
        }
    }

    /** Подгрузка старых сообщений: от самого раннего из уже загруженных. */
    private void doOlder(int idx, Task t) throws IOException {
        if (idx < 0 || idx >= chatIds.size() || chat == null) {
            return;
        }
        long from = chat.oldestTs();
        if (from <= 0) {
            return;
        }
        long id = ((Long) chatIds.elementAt(idx)).longValue();
        Vector older = fetchMsgs(id, PAGE, from);
        if (!alive(t) || chat == null) {
            return;
        }
        chat.prependOlder(older);
    }

    /** Запрос истории и разбор ответа в список сообщений (от старых к новым). from = 0: самые свежие. */
    private Vector fetchMsgs(long chatId, int n, long from) throws IOException {
        String path = "/history?chat=" + chatId + "&n=" + n;
        if (from > 0) {
            path = path + "&from=" + from;
        }
        Object o = Json.parse(Http.get(path));
        if (!(o instanceof Vector)) {
            String err = Json.getString(o, "e");
            throw new IOException(err != null ? err : "неожиданный ответ /history");
        }
        Vector arr = (Vector) o;
        Vector msgs = new Vector();
        for (int i = 0; i < arr.size(); i++) {
            Object x = arr.elementAt(i);
            Msg m = new Msg();
            String id = Json.getString(x, "i");
            String who = Json.getString(x, "a");
            String text = Json.getString(x, "x");
            m.id = id == null ? "" : id;
            m.who = who == null ? "" : who;
            m.text = text == null ? "" : text;
            m.ts = Json.getLong(x, "t");
            m.day = dayKey(m.ts);
            m.time = hhmm(m.ts);
            String s = Json.getString(x, "s"); // 1 = моё сообщение (отдаёт воркер)
            if (s != null) {
                m.mine = s.equals("1");
            } else {
                m.mine = myName.length() > 0 && myName.equals(m.who);
            }
            String read = Json.getString(x, "r");
            if (read != null) {
                m.readKnown = true;
                m.read = read.equals("1");
            }
            String recipientMark = Json.getString(x, "w");
            if (recipientMark != null) {
                m.recipientReadMark = Json.getLong(x, "w");
            }
            msgs.addElement(m);
        }
        return msgs;
    }

    private void markMessagesRead(long chatId, Vector msgs) {
        readStatus = null;
        Msg latest = null;
        for (int i = 0; i < msgs.size(); i++) {
            Msg m = (Msg) msgs.elementAt(i);
            if (!m.mine && (latest == null || m.ts > latest.ts)) {
                latest = m;
            }
        }
        if ((latest == null && chatMarkedRead)
                || (latest != null && (latest.ts <= 0 || latest.ts <= markedReadThrough
                || latest.id.equals(markedReadId)))) {
            return;
        }

        try {
            String path = "/read?chat=" + chatId;
            if (latest != null) {
                path = path + "&message=" + latest.id + "&mark=" + latest.ts;
            }
            Object result = Json.parse(Http.post(path, ""));
            String err = Json.getString(result, "e");
            if (err != null) {
                throw new IOException(err);
            }
            if (latest != null) {
                long confirmedMark = Json.getLong(result, "mark");
                if (confirmedMark < latest.ts) {
                    throw new IOException("сервер не подтвердил watermark");
                }
                markedReadThrough = Math.max(markedReadThrough, confirmedMark);
                markedReadId = latest.id;
            }
            chatMarkedRead = true;
            readErrorId = "";
            readStatus = "MAX подтвердил прочтение";
        } catch (IOException e) {
            String errorId = latest == null ? "chat:" + chatId : latest.id;
            if (!errorId.equals(readErrorId)) {
                String error = String.valueOf(e);
                if (error.indexOf("unknown route") >= 0) {
                    error = "обновите worker до v7-chat-read-count-v2";
                }
                log("Не удалось подтвердить прочтение: " + error);
                readErrorId = errorId;
            }
        }
    }

    /** Отправка текста в открытый чат, потом история загружается заново. */
        private void doSend(Task t) throws IOException {
        String text = pendingText;
        pendingText = null;
        if (text == null || histIdx < 0 || histChat == 0 || chat == null) {
            return;
        }
        text = text.trim();
        if (text.length() == 0) {
            return;
        }
        chat.setStatus(Ui.str(ui.lang, Ui.S_SENDING));
        sending = true;
        try {
            Object r = Json.parse(Http.post("/send?chat=" + histChat, text));
            String err = Json.getString(r, "e");
            if (err != null) {
                throw new IOException(err);
            }
        } finally {
            sending = false;
        }
        chat.clearDraft();
        doPoll(histIdx, t);
        chat.toEnd();
    }

    // ---------- Вспомогательное ----------

    /** Сообщение над нижней панелью на всех экранах (видно только на открытом). */
    private void status(String text) {
        if (ui != null) {
            ui.setStatus(text, 0);
        }
        if (chats != null) {
            chats.setStatus(text);
        }
        if (chat != null) {
            chat.setStatus(text);
        }
    }

    private void log(String line) {
        logBuf.append(line).append('\n');
        statusItem.setText(logBuf.toString());
        status(line);
    }

    private void showError(String msg, Displayable back) {
        Alert a = new Alert("Ошибка", msg, null, AlertType.ERROR);
        a.setTimeout(Alert.FOREVER);
        display.setCurrent(a, back);
    }

    /** Номер дня для сравнения, например 20261128. */
    static int dayKey(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTime(new Date(ms));
        return c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH);
    }

    private static final String[][] MONTHS = {
        {"January", "February", "March", "April", "May", "June", "July", "August", "September", "October",
         "November", "December"},
        {"января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября",
         "ноября", "декабря"}
    };

    /** Подпись даты на разделителе: Сегодня / Вчера / 28 ноября (с годом, если он не текущий). */
    static String dayLabel(int day, int lang) {
        long now = System.currentTimeMillis();
        if (day == dayKey(now)) {
            return lang == 1 ? "Сегодня" : "Today";
        }
        if (day == dayKey(now - 86400000L)) {
            return lang == 1 ? "Вчера" : "Yesterday";
        }
        int y = day / 10000;
        int mo = (day / 100) % 100;
        int d = day % 100;
        String s = lang == 1 ? d + " " + MONTHS[1][mo - 1] : MONTHS[0][mo - 1] + " " + d;
        if (y != dayKey(now) / 10000) {
            s = s + " " + y;
        }
        return s;
    }

    static String hhmm(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTime(new Date(ms));
        int h = c.get(Calendar.HOUR_OF_DAY);
        int m = c.get(Calendar.MINUTE);
        return (h < 10 ? "0" : "") + h + ":" + (m < 10 ? "0" : "") + m;
    }
}
