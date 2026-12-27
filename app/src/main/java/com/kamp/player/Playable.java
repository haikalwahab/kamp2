package com.kamp.player;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * Makes a playable copy of files the WebView player refuses, without touching the original:
 *  - Ogg Opus with a huge comment header (cover art embedded by downloaders): the picture is left out;
 *  - MP4/M4A whose index (moov) sits after the audio (mdat): the index is moved to the front.
 * Returns false when the file needs nothing (then the original is played).
 */
final class Playable {
    private Playable() { }

    static final int MAX = 120 * 1024 * 1024;   // larger files are played as they are

    static byte[] readAll(InputStream in, long len) throws IOException {
        if (len > MAX) return null;
        ByteArrayOutputStream o = new ByteArrayOutputStream(len > 0 ? (int) len : 1 << 20);
        byte[] b = new byte[64 * 1024];
        int n;
        while ((n = in.read(b)) > 0) {
            o.write(b, 0, n);
            if (o.size() > MAX) return null;
        }
        return o.toByteArray();
    }

    /** What kind of fix the first bytes call for: "ogg", "mp4" or null. */
    static String kind(byte[] h) {
        if (h.length >= 4 && h[0] == 'O' && h[1] == 'g' && h[2] == 'g' && h[3] == 'S') return "ogg";
        if (h.length >= 8 && h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p') return "mp4";
        return null;
    }

    // ---------- Ogg ----------
    static final int[] CRC = new int[256];
    static {
        for (int i = 0; i < 256; i++) {
            int r = i << 24;
            for (int k = 0; k < 8; k++) r = (r & 0x80000000) != 0 ? (r << 1) ^ 0x04c11db7 : r << 1;
            CRC[i] = r;
        }
    }

    static void setCrc(byte[] p, int off, int len) {
        p[off + 22] = p[off + 23] = p[off + 24] = p[off + 25] = 0;
        int c = 0;
        for (int i = 0; i < len; i++) c = (c << 8) ^ CRC[((c >>> 24) ^ p[off + i]) & 0xff];
        p[off + 22] = (byte) c; p[off + 23] = (byte) (c >>> 8); p[off + 24] = (byte) (c >>> 16); p[off + 25] = (byte) (c >>> 24);
    }

    static int le32(byte[] b, int o) { return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | (b[o + 2] & 0xff) << 16 | (b[o + 3] & 0xff) << 24; }
    static void putLe32(ByteArrayOutputStream o, int v) { o.write(v); o.write(v >>> 8); o.write(v >>> 16); o.write(v >>> 24); }

    /** Opus only (Vorbis keeps its setup header next to the comments, so it is left alone). */
    static boolean cleanOgg(byte[] d, File out) throws IOException {
        List<int[]> pages = new ArrayList<>();          // {offset, length, headerLength}
        int p = 0;
        boolean junk = false;                           // bytes between or after pages that are not Ogg (a broken download)
        while (p + 27 <= d.length) {
            if (d[p] != 'O' || d[p + 1] != 'g' || d[p + 2] != 'g' || d[p + 3] != 'S') {
                if (pages.isEmpty()) return false;
                int q = find(d, p + 1);
                junk = true;
                if (q < 0) break;
                p = q;
                continue;
            }
            int segs = d[p + 26] & 0xff, hl = 27 + segs, body = 0;
            if (p + hl > d.length) return false;
            for (int i = 0; i < segs; i++) body += d[p + 27 + i] & 0xff;
            if (p + hl + body > d.length) break;
            pages.add(new int[]{p, hl + body, hl});
            p += hl + body;
        }
        if (pages.size() < 3) return false;
        int[] p0 = pages.get(0);
        if (!new String(d, p0[0] + p0[2], Math.min(8, p0[1] - p0[2]), Charset.forName("ISO-8859-1")).equals("OpusHead")) return false;
        // the comment packet: from page 1 until a page whose last segment is shorter than 255
        ByteArrayOutputStream cm = new ByteArrayOutputStream();
        int last = -1;
        for (int i = 1; i < pages.size(); i++) {
            int[] pg = pages.get(i);
            int segs = d[pg[0] + 26] & 0xff, q = pg[0] + pg[2];
            for (int s = 0; s < segs; s++) {
                int l = d[pg[0] + 27 + s] & 0xff;
                cm.write(d, q, l);
                q += l;
            }
            if (segs > 0 && (d[pg[0] + 27 + segs - 1] & 0xff) < 255) { last = i; break; }
        }
        byte[] c = cm.toByteArray();
        if (last < 0 || c.length < 16 || (c.length < 32 * 1024 && !junk)) return false;
        if (!new String(c, 0, 8, Charset.forName("ISO-8859-1")).equals("OpusTags")) return false;
        // keep the vendor and the short tags (title, artist ...), leave out pictures and anything huge
        ByteArrayOutputStream nc = new ByteArrayOutputStream();
        nc.write(c, 0, 8);
        int o = 8, vl = le32(c, o);
        if (vl < 0 || o + 4 + vl > c.length) return false;
        nc.write(c, o, 4 + vl);
        o += 4 + vl;
        int n = le32(c, o);
        o += 4;
        List<int[]> keep = new ArrayList<>();
        for (int i = 0; i < n && o + 4 <= c.length; i++) {
            int l = le32(c, o);
            if (l < 0 || o + 4 + l > c.length) break;
            String head = new String(c, o + 4, Math.min(23, l), Charset.forName("ISO-8859-1")).toUpperCase();
            if (l <= 4096 && !head.startsWith("METADATA_BLOCK_PICTURE")) keep.add(new int[]{o, l});
            o += 4 + l;
        }
        putLe32(nc, keep.size());
        for (int[] k : keep) nc.write(c, k[0], 4 + k[1]);
        byte[] np = nc.toByteArray();
        if (np.length > 255 * 255 - 1) return false;

        FileOutputStream fo = new FileOutputStream(out);
        try {
            fo.write(d, p0[0], p0[1]);
            // one new page with the small comment packet
            int segs = np.length / 255 + 1;
            byte[] pg = new byte[27 + segs + np.length];
            System.arraycopy(d, p0[0], pg, 0, 27);
            pg[5] = 0;
            for (int i = 6; i < 14; i++) pg[i] = 0;               // granule 0 for header pages
            pg[18] = 1; pg[19] = pg[20] = pg[21] = 0;             // page number 1
            pg[26] = (byte) segs;
            for (int i = 0; i < segs - 1; i++) pg[27 + i] = (byte) 255;
            pg[27 + segs - 1] = (byte) (np.length % 255);
            System.arraycopy(np, 0, pg, 27 + segs, np.length);
            setCrc(pg, 0, pg.length);
            fo.write(pg);
            // the audio pages, renumbered
            int shift = last - 1;
            for (int i = last + 1; i < pages.size(); i++) {
                int[] a = pages.get(i);
                byte[] b = new byte[a[1]];
                System.arraycopy(d, a[0], b, 0, a[1]);
                int seq = le32(b, 18) - shift;
                b[18] = (byte) seq; b[19] = (byte) (seq >>> 8); b[20] = (byte) (seq >>> 16); b[21] = (byte) (seq >>> 24);
                setCrc(b, 0, b.length);
                fo.write(b);
            }
        } finally {
            fo.close();
        }
        return true;
    }

    static int find(byte[] d, int from) {
        for (int i = from; i + 4 <= d.length; i++)
            if (d[i] == 'O' && d[i + 1] == 'g' && d[i + 2] == 'g' && d[i + 3] == 'S') return i;
        return -1;
    }

    // ---------- MP4 ----------
    static long be32(byte[] b, int o) { return ((long) (b[o] & 0xff) << 24) | (b[o + 1] & 0xff) << 16 | (b[o + 2] & 0xff) << 8 | (b[o + 3] & 0xff); }
    static String type(byte[] b, int o) { return new String(b, o, 4, Charset.forName("ISO-8859-1")); }

    /** Moves the index (moov) in front of the audio (mdat) and corrects the chunk offsets it holds. */
    static boolean fastStart(byte[] d, File out) throws IOException {
        List<long[]> boxes = new ArrayList<>();         // {offset, size}
        List<String> types = new ArrayList<>();
        long p = 0;
        while (p + 8 <= d.length) {
            long sz = be32(d, (int) p);
            String t = type(d, (int) p + 4);
            if (sz == 1) {
                if (p + 16 > d.length) return false;
                sz = (be32(d, (int) p + 8) << 32) | be32(d, (int) p + 12);
            } else if (sz == 0) sz = d.length - p;
            if (sz < 8 || p + sz > d.length) return false;
            boxes.add(new long[]{p, sz});
            types.add(t);
            p += sz;
        }
        int mi = types.indexOf("moov"), di = types.indexOf("mdat");
        if (mi < 0 || di < 0 || mi < di) return false;
        long[] mv = boxes.get(mi);
        if (mv[1] > Integer.MAX_VALUE) return false;
        byte[] moov = new byte[(int) mv[1]];
        System.arraycopy(d, (int) mv[0], moov, 0, moov.length);
        if (!patch(moov, 8, moov.length, moov.length)) return false;
        FileOutputStream fo = new FileOutputStream(out);
        try {
            int start = 0;
            if (types.get(0).equals("ftyp")) {
                fo.write(d, 0, (int) boxes.get(0)[1]);
                start = 1;
            }
            fo.write(moov);
            for (int i = start; i < boxes.size(); i++) {
                if (i == mi) continue;
                long[] b = boxes.get(i);
                fo.write(d, (int) b[0], (int) b[1]);
            }
        } finally {
            fo.close();
        }
        return true;
    }

    /** Walks moov → trak → mdia → minf → stbl and shifts every stco/co64 entry. */
    static boolean patch(byte[] m, int from, int to, long shift) {
        int p = from;
        while (p + 8 <= to) {
            long sz = be32(m, p);
            String t = type(m, p + 4);
            if (sz < 8 || p + sz > to) return sz == 0 || p + 8 > to;
            int end = (int) (p + sz);
            if (t.equals("trak") || t.equals("mdia") || t.equals("minf") || t.equals("stbl")) {
                if (!patch(m, p + 8, end, shift)) return false;
            } else if (t.equals("stco")) {
                int n = (int) be32(m, p + 12);
                for (int i = 0; i < n; i++) {
                    int q = p + 16 + i * 4;
                    if (q + 4 > end) return false;
                    long v = be32(m, q) + shift;
                    if (v > 0xffffffffL) return false;
                    m[q] = (byte) (v >>> 24); m[q + 1] = (byte) (v >>> 16); m[q + 2] = (byte) (v >>> 8); m[q + 3] = (byte) v;
                }
            } else if (t.equals("co64")) {
                int n = (int) be32(m, p + 12);
                for (int i = 0; i < n; i++) {
                    int q = p + 16 + i * 8;
                    if (q + 8 > end) return false;
                    long v = ((be32(m, q) << 32) | be32(m, q + 4)) + shift;
                    for (int k = 7; k >= 0; k--) { m[q + k] = (byte) v; v >>>= 8; }
                }
            }
            p = end;
        }
        return true;
    }
}
