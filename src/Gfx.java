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


/** Общие помощники рисования для списка чатов и переписки. */
final class Gfx {
    static final int BG = 0x2B2B2B;
    static final int WHITE = 0xFFFFFF;
    static final int GREY = 0x9A9A9A;
    static final int BLUE = 0x7A6CFF;
    static final int MINE = 0x5547D6; // фон моих сообщений
    static final int OTHER = 0x3D3D3D; // фон чужих сообщений
    static final int MINE_LIGHT = 0x6559E6;
    static final int MINE_DARK = 0x4B3FC4;
    static final int OTHER_LIGHT = 0x484848;
    static final int OTHER_DARK = 0x383838;
    static final int[] PALETTE = {0xE57373, 0x64B5F6, 0x81C784, 0xFFB74D, 0xBA68C8, 0x4DD0E1, 0xF06292, 0xA1887F};

    static final Font F_NAME = Font.getFont(Font.FACE_SYSTEM, Font.STYLE_BOLD, Font.SIZE_SMALL);

    static int lerp(int a, int b, int t) {
        int r = ((a >> 16 & 255) * (256 - t) + (b >> 16 & 255) * t) >> 8;
        int g = ((a >> 8 & 255) * (256 - t) + (b >> 8 & 255) * t) >> 8;
        int bl = ((a & 255) * (256 - t) + (b & 255) * t) >> 8;
        return (r << 16) | (g << 8) | bl;
    }

    static void gradV(Graphics g, int x, int y, int w, int h, int c1, int c2) {
        for (int i = 0; i < h; i++) {
            g.setColor(lerp(c1, c2, i * 256 / h));
            g.drawLine(x, y + i, x + w - 1, y + i);
        }
    }

    static void gradRoundRect(Graphics g, int x, int y, int w, int h, int arcW, int arcH, int c1, int c2) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int radius = Math.min(Math.min(arcW, arcH) / 2, Math.min(w, h) / 2);
        for (int i = 0; i < h; i++) {
            int edge = Math.min(i, h - 1 - i);
            int inset = 0;
            if (edge < radius) {
                int depth = radius - edge;
                int span = (int) Math.sqrt(radius * radius - depth * depth);
                inset = radius - span;
            }
            int left = x + inset;
            int right = x + w - inset - 1;
            if (left <= right) {
                int t = h == 1 ? 0 : i * 256 / (h - 1);
                g.setColor(lerp(c1, c2, t));
                g.drawLine(left, y + i, right, y + i);
            }
        }
    }

    /** Цвет из палитры по имени: одному человеку всегда один и тот же. */
    static int colorOf(String s) {
        int hh = 7;
        for (int i = 0; i < s.length(); i++) {
            hh = hh * 31 + s.charAt(i);
        }
        return PALETTE[(hh & 0x7FFFFFFF) % PALETTE.length];
    }

    /** Высота нижней панели кнопок (такая же, как на экране входа). */
    static int barH(int w, int h) {
        float sc = Math.min(w / 360f, h / 640f);
        int b = Math.min((int) (h * 0.095f), Ui.F_BAR.getHeight() + (int) (30 * sc + 0.5f));
        return Math.max(b, Ui.F_BAR.getHeight() + 6);
    }

    /** Высота верхней полоски («статусбара»): тоньше нижней панели. */
    static int headH(int barH) {
        return Math.min(barH - 4, Math.max(Ui.F_TITLE_S.getHeight() + 10, barH * 3 / 4));
    }

    /** Круглая заглушка аватарки: цветной круг с первой буквой названия. */
    static void avatar(Graphics g, int cx, int cy, int r, String title) {
        g.setColor(colorOf(title));
        g.fillArc(cx - r, cy - r, 2 * r, 2 * r, 0, 360);
        String l = title.length() > 0 ? title.substring(0, 1).toUpperCase() : "?";
        Font f = r >= 16 ? Ui.F_TITLE_S : F_NAME;
        g.setFont(f);
        g.setColor(WHITE);
        g.drawString(l, cx, cy - f.getHeight() / 2, Graphics.TOP | Graphics.HCENTER);
    }

    /** Нижняя панель с двумя кнопками, как на экране входа. */
    static void bar(Graphics g, int w, int y, int bh, String left, String right, int pressed) {
        int half = w / 2;
        gradV(g, 0, y, w, bh, 0x444444, 0x232323);
        if (pressed != 0) {
            g.setColor(0x5A5A5A);
            g.fillRect(pressed == 1 ? 0 : half, y, half, bh);
        }
        g.setColor(0x5C5C5C);
        g.drawLine(0, y, w - 1, y);
        g.setColor(0x1A1A1A);
        g.drawLine(half, y + 1, half, y + bh - 1);
        g.setFont(Ui.F_BAR);
        int ty = y + (bh - Ui.F_BAR.getHeight()) / 2;
        int pad = Math.max(8, w / 26);
        g.setColor(WHITE);
        g.drawString(left, pad, ty, Graphics.TOP | Graphics.LEFT);
        g.drawString(right, w - pad, ty, Graphics.TOP | Graphics.RIGHT);
    }

    /** Верхняя полоска с градиентом. */
    static void head(Graphics g, int w, int hh) {
        gradV(g, 0, 0, w, hh, 0x484848, 0x2A2A2A);
        g.setColor(0x1A1A1A);
        g.drawLine(0, hh - 1, w - 1, hh - 1);
    }

    // ----- всплывающее меню «Функции» над левой кнопкой -----

    static int menuRowH() {
        return Ui.F_MED.getHeight() + 12;
    }

    static int menuW(int w, String[] items) {
        int m = 0;
        for (int i = 0; i < items.length; i++) {
            m = Math.max(m, Ui.F_MED.stringWidth(items[i]));
        }
        return Math.min(w - 4, m + 28);
    }

    /** bottom - верхняя граница нижней панели. */
    static void menu(Graphics g, int w, int bottom, String[] items, int sel) {
        int rh = menuRowH();
        int mw = menuW(w, items);
        int y = bottom - items.length * rh - 2;
        g.setColor(0x1C1C1C);
        g.fillRect(2, y - 2, mw, items.length * rh + 4);
        g.setColor(0x6A6A6A);
        g.drawRect(2, y - 2, mw - 1, items.length * rh + 3);
        g.setFont(Ui.F_MED);
        for (int i = 0; i < items.length; i++) {
            int ry = y + i * rh;
            g.setColor(i == sel ? 0x55509A : 0x2E2E2E);
            g.fillRect(4, ry, mw - 4, rh);
            g.setColor(WHITE);
            g.drawString(items[i], 14, ry + (rh - Ui.F_MED.getHeight()) / 2, Graphics.TOP | Graphics.LEFT);
        }
    }

    /** Номер пункта под точкой или -1. */
    static int menuHit(int w, int bottom, String[] items, int x, int y) {
        int rh = menuRowH();
        int mw = menuW(w, items);
        int top = bottom - items.length * rh - 2;
        if (x < 2 || x >= 2 + mw || y < top || y >= top + items.length * rh) {
            return -1;
        }
        return (y - top) / rh;
    }

    /** Плашка с сообщением над нижней панелью (или над полем ввода). */
    static void toast(Graphics g, int w, int bottom, String text) {
        Font f = Ui.F_SMALL;
        g.setFont(f);
        int tw = Math.min(w - 12, f.stringWidth(text) + 24);
        int th = f.getHeight() + 12;
        int x = (w - tw) / 2;
        int y = bottom - th - 8;
        g.setColor(0x161616);
        g.fillRect(x, y, tw, th);
        g.setColor(0x5A5A5A);
        g.drawRect(x, y, tw - 1, th - 1);
        g.setColor(WHITE);
        g.drawString(Ui.fit(text, f, tw - 14), w / 2, y + 6, Graphics.TOP | Graphics.HCENTER);
    }

    /** Перенос текста по ширине, с переводами строк и разбиением слишком длинных слов. */
    static Vector wrapText(String s, Font f, int maxW) {
        Vector out = new Vector();
        int i = 0;
        int n = s.length();
        while (i <= n) {
            int j = s.indexOf('\n', i);
            if (j < 0) {
                j = n;
            }
            String para = s.substring(i, j);
            if (para.length() > 0 && para.charAt(para.length() - 1) == '\r') {
                para = para.substring(0, para.length() - 1);
            }
            if (para.length() == 0) {
                out.addElement("");
            } else {
                Vector ls = Ui.wrap(para, f, maxW);
                for (int k = 0; k < ls.size(); k++) {
                    String l = (String) ls.elementAt(k);
                    while (f.stringWidth(l) > maxW && l.length() > 1) {
                        int cut = l.length() - 1;
                        while (cut > 1 && f.stringWidth(l.substring(0, cut)) > maxW) {
                            cut--;
                        }
                        out.addElement(l.substring(0, cut));
                        l = l.substring(cut);
                    }
                    out.addElement(l);
                }
            }
            i = j + 1;
        }
        return out;
    }
}
