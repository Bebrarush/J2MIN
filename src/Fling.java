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


/** Кинетическая прокрутка: после отпускания пальца лист ещё катится и плавно тормозит. */
final class Fling implements Runnable {
    private final Flingable target;
    private volatile int gen = 0;
    private volatile boolean active = false;
    private float v;
    private float rem;
    private float vel;
    private long tLast;
    private int yLast;

    Fling(Flingable t) {
        this.target = t;
    }

    /** Палец лёг на экран. Возвращает true, если в этот момент лист ещё катился (тап тогда не считаем). */
    boolean down(int y) {
        boolean was = active;
        gen++;
        active = false;
        vel = 0;
        tLast = System.currentTimeMillis();
        yLast = y;
        return was;
    }

    void move(int y) {
        long now = System.currentTimeMillis();
        long dt = now - tLast;
        if (dt > 0) {
            float inst = (yLast - y) / (float) dt;
            vel = vel * 0.6f + inst * 0.4f;
            tLast = now;
            yLast = y;
        }
    }

    /** Палец поднят: если он двигался достаточно быстро, запускаем прокрутку. */
    void up() {
        if (System.currentTimeMillis() - tLast > 120) {
            return;
        }
        float v0 = vel;
        if (v0 > 3f) {
            v0 = 3f;
        }
        if (v0 < -3f) {
            v0 = -3f;
        }
        if (Math.abs(v0) < 0.12f) {
            return;
        }
        v = v0;
        rem = 0f;
        gen++;
        active = true;
        new Thread(this).start();
    }

    public void run() {
        int my = gen;
        long last = System.currentTimeMillis();
        while (gen == my && active) {
            try {
                Thread.sleep(30);
            } catch (InterruptedException e) {
            }
            if (gen != my) {
                return;
            }
            long now = System.currentTimeMillis();
            rem += v * (now - last);
            last = now;
            int d = (int) rem;
            if (d != 0) {
                rem -= d;
                if (!target.scrollBy(d)) {
                    break;
                }
            }
            v *= 0.94f;
            if (Math.abs(v) < 0.03f) {
                break;
            }
        }
        if (gen == my) {
            active = false;
        }
    }
}
