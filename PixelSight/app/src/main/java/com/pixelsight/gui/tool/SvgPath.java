package com.pixelsight.gui.tool;

import android.graphics.Path;

import java.util.ArrayList;
import java.util.List;

/**
 * A small SVG path-data parser for the Phosphor {@code pathData} strings in the reference
 * {@code native/ui/kit/.../icon/KitIcons.kt}. The kit's vectors are 256×256; {@link KitIcons} scales them onto the
 * Android {@link Path} that {@code KitToolGlyph} draws. Commands M,m,L,l,H,h,V,v,C,c,S,s,Q,q,T,t,A,a,Z,z are supported
 * (Phosphor uses M/L/H/V/C/A/Z, mostly relative arcs). Java 8, no third-party parser.
 */
public final class SvgPath {
    /** The ONE command alphabet (SVG path grammar). tokenize() and isCommand() must never
     *  drift apart: a missing lowercase c/s/q/t made those letters part of a number token. */
    private static final String COMMANDS = "MmLlHhVvCcSsQqTtAaZz";

    /** Bad path data: caught at the parse() boundary so a glyph never crashes the frame. */
    private static final class BadPathData extends RuntimeException {
        BadPathData(String m) { super(m); }
    }

    private final List<String> tokens = new ArrayList<>();
    private int at;
    private float cx, cy, sx, sy;
    private char cmd = 0;
    private float lastCx, lastCy; // last cubic control point (S/s) or quad control (T/t)
    private char lastCtrlCmd;
    private final Path path;

    private SvgPath(Path path) { this.path = path; }

    /** Parse SVG path data into {@code out}, scaling every coordinate by {@code scale}.
     *  Malformed data is contained here: one bad glyph must not abort the whole frame. */
    public static void parse(Path out, String data, float scale) {
        if (out == null || data == null || data.isEmpty()) return;
        try {
            new SvgPath(out).run(data, scale);
        } catch (BadPathData | NumberFormatException | IndexOutOfBoundsException ignored) {
            // Keep whatever the Path already holds; the caller continues drawing the next glyph.
        }
    }

    private void run(String data, float scale) {
        tokenize(data);
        while (at < tokens.size()) {
            String t = tokens.get(at);
            if (isCommand(t)) { cmd = t.charAt(0); at++; }
            // A command may be followed by several coordinate sets (implicit repetition).
            switch (cmd) {
                case 'M': case 'm': doM(scale, cmd == 'm'); break;
                case 'L': case 'l': doL(scale, cmd == 'l'); break;
                case 'H': case 'h': doH(scale, cmd == 'h'); break;
                case 'V': case 'v': doV(scale, cmd == 'v'); break;
                case 'C': case 'c': doC(scale, cmd == 'c'); break;
                case 'S': case 's': doS(scale, cmd == 's'); break;
                case 'Q': case 'q': doQ(scale, cmd == 'q'); break;
                case 'T': case 't': doT(scale, cmd == 't'); break;
                case 'A': case 'a': doA(scale, cmd == 'a'); break;
                case 'Z': case 'z':
                    // 'Z' takes no operands: the command letter was already consumed at the top of
                    // the loop, so 'at' points at the NEXT token. Advancing here would swallow the
                    // next command (Phosphor writes "...Zm56-12a..."), dropping every later subpath.
                    path.close(); cx = sx; cy = sy; cmd = 0; break;
                default: at++; break;
            }
            if (cmd == 'M') cmd = 'L';
            if (cmd == 'm') cmd = 'l';
        }
    }

    private void tokenize(String s) {
        StringBuilder num = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (COMMANDS.indexOf(c) >= 0) {
                if (num.length() > 0) { tokens.add(num.toString()); num.setLength(0); }
                tokens.add(String.valueOf(c));
            } else if (c == ',' || c == ' ' || c == '\n' || c == '\t' || c == '\r') {
                if (num.length() > 0) { tokens.add(num.toString()); num.setLength(0); }
            } else {
                // A new number starts after an exponent / when a second decimal point or a sign appears.
                if (num.length() > 0 && ((c == '-' || c == '+') && num.charAt(num.length() - 1) != 'e'
                        && num.charAt(num.length() - 1) != 'E'
                        || c == '.' && num.toString().indexOf('.') >= 0)) {
                    tokens.add(num.toString()); num.setLength(0);
                }
                num.append(c);
            }
        }
        if (num.length() > 0) tokens.add(num.toString());
    }

    private static boolean isCommand(String t) {
        return t.length() == 1 && COMMANDS.indexOf(t.charAt(0)) >= 0;
    }

    private boolean more() { return at < tokens.size() && !isCommand(tokens.get(at)); }
    /** A command needs exactly {@code count} operand tokens; a command letter or the end of
     *  the stream means the data is malformed (implicit repetition ran out mid-group). */
    private void need(int count) {
        for (int i = 0; i < count; i++) {
            if (!more()) throw new BadPathData("operand " + i + " of '" + cmd + "' at token " + at);
            at++;
        }
        at -= count;
    }
    private float n() {
        if (!more()) throw new BadPathData("number expected at token " + at);
        return Float.parseFloat(tokens.get(at++));
    }
    private void move(float x, float y) { cx = x; cy = y; }

    private void doM(float k, boolean rel) {
        need(2);
        float x = n() * k, y = n() * k;
        if (rel) { x += cx; y += cy; }
        path.moveTo(x, y); sx = x; sy = y; move(x, y);
        lastCtrlCmd = 0;
    }

    private void doL(float k, boolean rel) {
        need(2);
        float x = n() * k, y = n() * k;
        if (rel) { x += cx; y += cy; }
        path.lineTo(x, y); move(x, y); lastCtrlCmd = 0;
    }

    private void doH(float k, boolean rel) {
        need(1);
        float x = n() * k;
        if (rel) x += cx;
        path.lineTo(x, cy); cx = x; lastCtrlCmd = 0;
    }

    private void doV(float k, boolean rel) {
        need(1);
        float y = n() * k;
        if (rel) y += cy;
        path.lineTo(cx, y); cy = y; lastCtrlCmd = 0;
    }

    private void doC(float k, boolean rel) {
        need(6);
        float x1 = n() * k, y1 = n() * k, x2 = n() * k, y2 = n() * k, x = n() * k, y = n() * k;
        if (rel) { x1 += cx; y1 += cy; x2 += cx; y2 += cy; x += cx; y += cy; }
        path.cubicTo(x1, y1, x2, y2, x, y);
        lastCx = x2; lastCy = y2; lastCtrlCmd = 'C';
        move(x, y);
    }

    private void doS(float k, boolean rel) {
        need(4);
        float x2 = n() * k, y2 = n() * k, x = n() * k, y = n() * k;
        if (rel) { x2 += cx; y2 += cy; x += cx; y += cy; }
        float x1 = cx, y1 = cy;
        if (lastCtrlCmd == 'C') { x1 = 2 * cx - lastCx; y1 = 2 * cy - lastCy; }
        path.cubicTo(x1, y1, x2, y2, x, y);
        lastCx = x2; lastCy = y2; lastCtrlCmd = 'C';
        move(x, y);
    }

    private void doQ(float k, boolean rel) {
        need(4);
        float x1 = n() * k, y1 = n() * k, x = n() * k, y = n() * k;
        if (rel) { x1 += cx; y1 += cy; x += cx; y += cy; }
        // Quadratic → cubic (SVG F.6.5).
        float c1x = cx + 2f / 3f * (x1 - cx), c1y = cy + 2f / 3f * (y1 - cy);
        float c2x = x + 2f / 3f * (x1 - x), c2y = y + 2f / 3f * (y1 - y);
        path.cubicTo(c1x, c1y, c2x, c2y, x, y);
        lastCx = x1; lastCy = y1; lastCtrlCmd = 'Q';
        move(x, y);
    }

    private void doT(float k, boolean rel) {
        need(2);
        float x = n() * k, y = n() * k;
        if (rel) { x += cx; y += cy; }
        float x1 = cx, y1 = cy;
        if (lastCtrlCmd == 'Q') { x1 = 2 * cx - lastCx; y1 = 2 * cy - lastCy; }
        float c1x = cx + 2f / 3f * (x1 - cx), c1y = cy + 2f / 3f * (y1 - cy);
        float c2x = x + 2f / 3f * (x1 - x), c2y = y + 2f / 3f * (y1 - y);
        path.cubicTo(c1x, c1y, c2x, c2y, x, y);
        lastCx = x1; lastCy = y1; lastCtrlCmd = 'Q';
        move(x, y);
    }

    /** SVG endpoint-arc → one or more cubic Béziers (F.6.5). */
    private void doA(float k, boolean rel) {
        need(7);
        float rx = Math.abs(n() * k), ry = Math.abs(n() * k);
        float rot = n();
        int large = (int) n(), sweep = (int) n();
        float x = n() * k, y = n() * k;
        if (rel) { x += cx; y += cy; }
        if (rx == 0 || ry == 0 || (cx == x && cy == y)) { path.lineTo(x, y); move(x, y); return; }
        double phi = Math.toRadians(rot);
        double cosP = Math.cos(phi), sinP = Math.sin(phi);
        double dx2 = (cx - x) / 2.0, dy2 = (cy - y) / 2.0;
        double x1p = cosP * dx2 + sinP * dy2;
        double y1p = -sinP * dx2 + cosP * dy2;
        double lambda = x1p * x1p / (rx * rx) + y1p * y1p / (ry * ry);
        if (lambda > 1) { double sq = Math.sqrt(lambda); rx *= sq; ry *= sq; }
        double num = rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p;
        double den = rx * rx * y1p * y1p + ry * ry * x1p * x1p;
        double factor = Math.sqrt(Math.max(0, num / den));
        if (large == sweep) factor = -factor;
        double cxp = factor * (rx * y1p / ry);
        double cyp = factor * (-ry * x1p / rx);
        double mx = (cx + x) / 2.0, my = (cy + y) / 2.0;
        double centerX = cosP * cxp - sinP * cyp + mx;
        double centerY = sinP * cxp + cosP * cyp + my;
        double theta1 = Math.atan2((y1p - cyp) / ry, (x1p - cxp) / rx);
        double theta2 = Math.atan2((-y1p - cyp) / ry, (-x1p - cxp) / rx);
        double delta = theta2 - theta1;
        if (sweep == 0 && delta > 0) delta -= 2 * Math.PI;
        else if (sweep != 0 && delta < 0) delta += 2 * Math.PI;
        int segs = (int) Math.max(1, Math.ceil(Math.abs(delta) / (Math.PI / 2)));
        double step = delta / segs;
        double t = 4.0 / 3.0 * Math.tan(step / 4);
        for (int i = 0; i < segs; i++) {
            double a1 = theta1 + i * step, a2 = a1 + step;
            double cos1 = Math.cos(a1), sin1 = Math.sin(a1), cos2 = Math.cos(a2), sin2 = Math.sin(a2);
            double ex = cosP * rx * cos2 - sinP * ry * sin2 + centerX;
            double ey = sinP * rx * cos2 + cosP * ry * sin2 + centerY;
            double d1x = -cosP * rx * sin1 * t - sinP * ry * cos1 * t;
            double d1y = -sinP * rx * sin1 * t + cosP * ry * cos1 * t;
            double d2x = cosP * rx * sin2 * t + sinP * ry * cos2 * t;
            double d2y = sinP * rx * sin2 * t - cosP * ry * cos2 * t;
            double sx0 = cosP * rx * cos1 - sinP * ry * sin1 + centerX;
            double sy0 = sinP * rx * cos1 + cosP * ry * sin1 + centerY;
            // d2 is already (-dE/da * t); the second control point is E + d2, not E - d2.
            path.cubicTo((float) (sx0 + d1x), (float) (sy0 + d1y),
                    (float) (ex + d2x), (float) (ey + d2y), (float) ex, (float) ey);
        }
        move(x, y); lastCtrlCmd = 0;
    }

    private SvgPath() { this.path = null; }
}
