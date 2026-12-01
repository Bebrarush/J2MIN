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


/** Одна проверка адреса в отдельном потоке; этап показывает, где именно она застряла. */
final class Probe implements Runnable {
    private final String url;
    private final boolean omega;
    volatile String stage = "open";
    private String result = null;
    private HttpConnection conn = null;

    Probe(String url, boolean omega) {
        this.url = url;
        this.omega = omega;
    }

    public void run() {
        long t0 = System.currentTimeMillis();
        String r;
        try {
            if (omega) {
                conn = (HttpConnection) Connector.open(url, Connector.READ_WRITE, true);
            } else {
                conn = (HttpConnection) Connector.open(url);
            }
            stage = "request";
            conn.setRequestMethod(HttpConnection.GET);
            if (omega) {
                conn.setRequestProperty("User-Agent", Http.UA);
                conn.setRequestProperty("Connection", "close");
            }
            stage = "response";
            int code = conn.getResponseCode();
            r = "HTTP " + code + " за " + (System.currentTimeMillis() - t0) + " мс";
        } catch (Throwable e) {
            r = e.getClass().getName() + ": " + e.getMessage()
                    + " (этап: " + stage + ", " + (System.currentTimeMillis() - t0) + " мс)";
        }
        synchronized (this) {
            result = r;
            notifyAll();
        }
        abort();
    }

    synchronized String waitResult(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (result == null) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) {
                break;
            }
            try {
                wait(left);
            } catch (InterruptedException e) {
            }
        }
        return result;
    }

    void abort() {
        try {
            if (conn != null) {
                conn.close();
            }
        } catch (Throwable e) {
        }
    }
}
