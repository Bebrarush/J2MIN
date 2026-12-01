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


/** HTTP-запросы к прокси. */
final class Http {

    // Как у Omega: этот User-Agent и режим с таймаутами
    static volatile HttpConnection active = null; // текущее соединение, чтобы можно было оборвать

    /** Закрывает активное соединение из другого потока: заблокированное чтение сразу падает с исключением. */
    static void abort() {
        HttpConnection c = active;
        if (c != null) {
            try {
                c.close();
            } catch (Throwable e) {
            }
        }
    }

    static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36";
    
    static String get(String path) throws IOException {
        HttpConnection c = null;
        InputStream in = null;
        try {
            c = (HttpConnection) Connector.open(Max.baseUrl + path, Connector.READ_WRITE, true);
            active = c;
            c.setRequestMethod(HttpConnection.GET);
            c.setRequestProperty("X-Key", Max.appKey);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Connection", "close");
            int code = c.getResponseCode();
            in = c.openInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            String body = new String(out.toByteArray(), "UTF-8");
            if (code != HttpConnection.HTTP_OK) {
                throw new IOException("HTTP " + code + ": " + cut(body, 80));
            }
            return body;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException e) {
                }
            }
            if (active == c) {
                active = null;
            }
            if (c != null) {
                try {
                    c.close();
                } catch (IOException e) {
                }
            }
        }
    }

    /** POST с текстовым телом (UTF-8). Возвращает тело ответа. */
    static String post(String path, String text) throws IOException {
        HttpConnection c = null;
        DataOutputStream os = null;
        InputStream in = null;
        try {
            byte[] data = text.getBytes("UTF-8");
            c = (HttpConnection) Connector.open(Max.baseUrl + path, Connector.READ_WRITE, true);
            active = c;
            c.setRequestMethod(HttpConnection.POST);
            c.setRequestProperty("X-Key", Max.appKey);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Connection", "close");
            c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
            c.setRequestProperty("Content-Length", String.valueOf(data.length));
            os = c.openDataOutputStream();
            os.write(data);
            os.flush();
            os.close();
            os = null;
            int code = c.getResponseCode();
            in = c.openInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            String body = new String(out.toByteArray(), "UTF-8");
            if (code != HttpConnection.HTTP_OK) {
                throw new IOException("HTTP " + code + ": " + cut(body, 80));
            }
            return body;
        } finally {
            if (os != null) {
                try {
                    os.close();
                } catch (IOException e) {
                }
            }
            if (in != null) {
                try {
                    in.close();
                } catch (IOException e) {
                }
            }
            if (active == c) {
                active = null;
            }
            if (c != null) {
                try {
                    c.close();
                } catch (IOException e) {
                }
            }
        }
    }

    /** Проверка адреса без ключа с ограничением по времени: код ответа, исключение или "нет ответа" с этапом.
     *  omega=true: открытие и заголовки как у Omega (режим с таймаутами, User-Agent, Connection: close). */
    static String probe(String url, int timeoutMs, boolean omega) {
        Probe p = new Probe(url, omega);
        new Thread(p).start();
        String r = p.waitResult(timeoutMs);
        if (r == null) {
            p.abort();
            return "нет ответа " + (timeoutMs / 1000) + " с, этап: " + p.stage;
        }
        return r;
    }

    static String cut(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n) + "...";
    }
}
