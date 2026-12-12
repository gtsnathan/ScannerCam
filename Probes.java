package com.nathan.scannercam.scan;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Testes de rede: porta TCP, banner HTTP e RTSP. */
public final class Probes {

    public static final int NONE = 0, OPEN = 1, REFUSED = 2;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private Probes() {}

    /** OPEN = porta aberta; REFUSED = o aparelho existe mas a porta está fechada. */
    public static int tcp(String host, int port, int timeoutMs) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return OPEN;
        } catch (ConnectException e) {
            String m = e.getMessage();
            return (m != null && m.toLowerCase().contains("refused")) ? REFUSED : NONE;
        } catch (IOException e) {
            return NONE;
        } finally {
            try { s.close(); } catch (IOException ignored) {}
        }
    }

    /** Envia uma requisição e lê a resposta (até maxBytes ou o tempo acabar). */
    static String exchange(String host, int port, String request, int timeoutMs, int maxBytes) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setSoTimeout(timeoutMs);
            OutputStream out = s.getOutputStream();
            out.write(request.getBytes(UTF8));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            long end = System.currentTimeMillis() + timeoutMs;
            try {
                int n;
                while (buf.size() < maxBytes && System.currentTimeMillis() < end && (n = in.read(chunk)) != -1) {
                    buf.write(chunk, 0, n);
                }
            } catch (SocketTimeoutException ignored) {
                // usa o que chegou
            }
            if (buf.size() == 0) return null;
            return new String(buf.toByteArray(), UTF8);
        } catch (IOException e) {
            return null;
        } finally {
            try { s.close(); } catch (IOException ignored) {}
        }
    }

    public static class HttpInfo {
        public String status, server, title, realm, location, raw;
    }

    public static HttpInfo http(String host, int port, int timeoutMs) {
        String req = "GET / HTTP/1.0\r\nHost: " + host + "\r\nUser-Agent: Mozilla/5.0 (Linux; Android)\r\n"
                + "Accept: */*\r\nConnection: close\r\n\r\n";
        String resp = exchange(host, port, req, timeoutMs, 16384);
        if (resp == null || !resp.startsWith("HTTP/")) return null;
        HttpInfo h = new HttpInfo();
        h.raw = resp;
        int eol = resp.indexOf("\r\n");
        h.status = eol > 0 ? resp.substring(0, eol) : resp;
        int sep = resp.indexOf("\r\n\r\n");
        String headers = sep > 0 ? resp.substring(0, sep) : resp;
        h.server = header(headers, "Server");
        h.location = header(headers, "Location");
        String auth = header(headers, "WWW-Authenticate");
        if (auth != null) {
            Matcher m = Pattern.compile("realm=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE).matcher(auth);
            h.realm = m.find() ? m.group(1) : auth;
        }
        Matcher t = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(resp);
        if (t.find()) {
            String title = t.group(1).replaceAll("\\s+", " ").trim();
            if (!title.isEmpty()) h.title = title.length() > 80 ? title.substring(0, 80) : title;
        }
        return h;
    }

    public static class RtspInfo {
        public String status, server;
    }

    public static RtspInfo rtsp(String host, int port, int timeoutMs) {
        String req = "OPTIONS rtsp://" + host + ":" + port + "/ RTSP/1.0\r\nCSeq: 1\r\nUser-Agent: ScannerCam\r\n\r\n";
        String resp = exchange(host, port, req, timeoutMs, 2048);
        if (resp == null || !resp.startsWith("RTSP/")) return null;
        RtspInfo r = new RtspInfo();
        int eol = resp.indexOf("\r\n");
        r.status = eol > 0 ? resp.substring(0, eol) : resp;
        r.server = header(resp, "Server");
        return r;
    }

    static String header(String headers, String name) {
        for (String line : headers.split("\r?\n")) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase(name)) {
                String v = line.substring(c + 1).trim();
                return v.isEmpty() ? null : v;
            }
        }
        return null;
    }
}
