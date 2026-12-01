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


/** Минимальный разбор JSON: объект - Hashtable, массив - Vector, число - Long, строка - String. */
final class Json {
    private final String s;
    private int p;

    private Json(String s) {
        this.s = s;
        this.p = 0;
    }

    static Object parse(String text) throws IOException {
        Json j = new Json(text);
        return j.value();
    }

    /** Значение поля объекта как строка; null, если поля нет. */
    static String getString(Object obj, String key) {
        if (!(obj instanceof Hashtable)) {
            return null;
        }
        Object v = ((Hashtable) obj).get(key);
        return v == null ? null : v.toString();
    }

    static long getLong(Object obj, String key) {
        String v = getString(obj, key);
        if (v == null) {
            return 0;
        }
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private IOException err(String what) {
        return new IOException("JSON: " + what + " @" + p);
    }

    private void ws() {
        while (p < s.length() && s.charAt(p) <= ' ') {
            p++;
        }
    }

    private Object value() throws IOException {
        ws();
        if (p >= s.length()) {
            throw err("неожиданный конец");
        }
        char c = s.charAt(p);
        if (c == '{') {
            return object();
        }
        if (c == '[') {
            return array();
        }
        if (c == '"') {
            return string();
        }
        if (s.startsWith("true", p)) {
            p += 4;
            return new Boolean(true);
        }
        if (s.startsWith("false", p)) {
            p += 5;
            return new Boolean(false);
        }
        if (s.startsWith("null", p)) {
            p += 4;
            return null;
        }
        return number();
    }

    private Hashtable object() throws IOException {
        Hashtable h = new Hashtable();
        p++;
        ws();
        if (p < s.length() && s.charAt(p) == '}') {
            p++;
            return h;
        }
        while (true) {
            ws();
            if (p >= s.length() || s.charAt(p) != '"') {
                throw err("ожидался ключ");
            }
            String k = string();
            ws();
            if (p >= s.length() || s.charAt(p) != ':') {
                throw err("ожидалось ':'");
            }
            p++;
            Object v = value();
            if (v != null) {
                h.put(k, v);
            }
            ws();
            if (p >= s.length()) {
                throw err("неожиданный конец");
            }
            char c = s.charAt(p++);
            if (c == '}') {
                return h;
            }
            if (c != ',') {
                throw err("ожидалось ',' или '}'");
            }
        }
    }

    private Vector array() throws IOException {
        Vector v = new Vector();
        p++;
        ws();
        if (p < s.length() && s.charAt(p) == ']') {
            p++;
            return v;
        }
        while (true) {
            v.addElement(value());
            ws();
            if (p >= s.length()) {
                throw err("неожиданный конец");
            }
            char c = s.charAt(p++);
            if (c == ']') {
                return v;
            }
            if (c != ',') {
                throw err("ожидалось ',' или ']'");
            }
        }
    }

    private String string() throws IOException {
        StringBuffer b = new StringBuffer();
        p++;
        while (p < s.length()) {
            char c = s.charAt(p++);
            if (c == '"') {
                return b.toString();
            }
            if (c == '\\') {
                if (p >= s.length()) {
                    break;
                }
                char e = s.charAt(p++);
                switch (e) {
                    case 'n':
                        b.append('\n');
                        break;
                    case 'r':
                        b.append('\r');
                        break;
                    case 't':
                        b.append('\t');
                        break;
                    case 'b':
                        b.append('\b');
                        break;
                    case 'f':
                        b.append('\f');
                        break;
                    case 'u':
                        if (p + 4 > s.length()) {
                            throw err("обрезан \\u");
                        }
                        try {
                            b.append((char) Integer.parseInt(s.substring(p, p + 4), 16));
                        } catch (NumberFormatException ex) {
                            throw err("плохой \\u");
                        }
                        p += 4;
                        break;
                    default:
                        b.append(e);
                        break;
                }
            } else {
                b.append(c);
            }
        }
        throw err("строка не закрыта");
    }

    private Object number() throws IOException {
        int st = p;
        boolean isInt = true;
        while (p < s.length()) {
            char c = s.charAt(p);
            if ((c >= '0' && c <= '9') || c == '-' || c == '+') {
                p++;
            } else if (c == '.' || c == 'e' || c == 'E') {
                isInt = false;
                p++;
            } else {
                break;
            }
        }
        if (p == st) {
            throw err("неожиданный символ '" + s.charAt(p) + "'");
        }
        String t = s.substring(st, p);
        if (!isInt) {
            return t;
        }
        try {
            return new Long(Long.parseLong(t));
        } catch (NumberFormatException e) {
            return t;
        }
    }
}
