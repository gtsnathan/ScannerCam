package com.nathan.scannercam.scan;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Descoberta por multicast: ONVIF (câmeras) e SSDP/UPnP (TVs, roteadores, etc). */
public final class Discovery {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    public static final String MULTICAST = "239.255.255.250";

    private Discovery() {}

    // ---------------- ONVIF / WS-Discovery ----------------

    public static class OnvifResult {
        public String ip, name, hardware, xaddrs;
    }

    private static String probe(boolean withType) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<e:Envelope xmlns:e=\"http://www.w3.org/2003/05/soap-envelope\" "
                + "xmlns:w=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\" "
                + "xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\" "
                + "xmlns:dn=\"http://www.onvif.org/ver10/network/wsdl\">"
                + "<e:Header><w:MessageID>uuid:" + UUID.randomUUID() + "</w:MessageID>"
                + "<w:To e:mustUnderstand=\"true\">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>"
                + "<w:Action e:mustUnderstand=\"true\">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>"
                + "</e:Header><e:Body><d:Probe>"
                + (withType ? "<d:Types>dn:NetworkVideoTransmitter</d:Types>" : "")
                + "</d:Probe></e:Body></e:Envelope>";
    }

    public static List<OnvifResult> onvif(List<String> targets, int waitMs) {
        Map<String, OnvifResult> found = new LinkedHashMap<>();
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            sock.setSoTimeout(250);
            byte[][] msgs = {probe(true).getBytes(UTF8), probe(false).getBytes(UTF8)};
            for (String t : targets) {
                InetAddress a = InetAddress.getByName(t);
                for (byte[] m : msgs) {
                    try { sock.send(new DatagramPacket(m, m.length, a, 3702)); } catch (Exception ignored) {}
                }
            }
            byte[] buf = new byte[65535];
            long end = System.currentTimeMillis() + waitMs;
            while (System.currentTimeMillis() < end) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try { sock.receive(p); } catch (SocketTimeoutException e) { continue; }
                String xml = new String(p.getData(), 0, p.getLength(), UTF8);
                if (!xml.contains("ProbeMatch")) continue;
                String ip = p.getAddress().getHostAddress();
                OnvifResult r = found.get(ip);
                if (r == null) { r = new OnvifResult(); r.ip = ip; found.put(ip, r); }
                String scopes = tag(xml, "Scopes");
                if (scopes != null) {
                    String n = scope(scopes, "name");
                    String h = scope(scopes, "hardware");
                    if (n != null) r.name = n;
                    if (h != null) r.hardware = h;
                }
                String x = tag(xml, "XAddrs");
                if (x != null) r.xaddrs = x.trim().split("\\s+")[0];
            }
        } catch (Exception ignored) {
        } finally {
            if (sock != null) sock.close();
        }
        return new ArrayList<>(found.values());
    }

    private static String scope(String scopes, String key) {
        Matcher m = Pattern.compile("onvif://www\\.onvif\\.org/" + key + "/(\\S+)", Pattern.CASE_INSENSITIVE).matcher(scopes);
        if (!m.find()) return null;
        try { return URLDecoder.decode(m.group(1), "UTF-8").replace('_', ' '); }
        catch (Exception e) { return m.group(1); }
    }

    // ---------------- SSDP / UPnP ----------------

    public static class SsdpResult {
        public String ip, server, location, friendlyName, manufacturer, model;
    }

    public static List<SsdpResult> ssdp(int waitMs) {
        Map<String, SsdpResult> found = new LinkedHashMap<>();
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            sock.setSoTimeout(250);
            String req = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n"
                    + "MX: 2\r\nST: ssdp:all\r\n\r\n";
            byte[] m = req.getBytes(UTF8);
            InetAddress a = InetAddress.getByName(MULTICAST);
            for (int i = 0; i < 2; i++) sock.send(new DatagramPacket(m, m.length, a, 1900));
            byte[] buf = new byte[8192];
            long end = System.currentTimeMillis() + waitMs;
            while (System.currentTimeMillis() < end) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try { sock.receive(p); } catch (SocketTimeoutException e) { continue; }
                String resp = new String(p.getData(), 0, p.getLength(), UTF8);
                String ip = p.getAddress().getHostAddress();
                SsdpResult r = found.get(ip);
                if (r == null) { r = new SsdpResult(); r.ip = ip; found.put(ip, r); }
                if (r.server == null) r.server = Probes.header(resp, "SERVER");
                if (r.location == null) r.location = Probes.header(resp, "LOCATION");
            }
        } catch (Exception ignored) {
        } finally {
            if (sock != null) sock.close();
        }
        for (SsdpResult r : found.values()) {
            if (r.location == null) continue;
            String xml = fetch(r.location, 1500);
            if (xml == null) continue;
            r.friendlyName = tag(xml, "friendlyName");
            r.manufacturer = tag(xml, "manufacturer");
            r.model = tag(xml, "modelName");
        }
        return new ArrayList<>(found.values());
    }

    private static String fetch(String url, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while (out.size() < 65536 && (n = in.read(b)) != -1) out.write(b, 0, n);
            return new String(out.toByteArray(), UTF8);
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Conteúdo de uma tag XML, ignorando prefixo de namespace. */
    static String tag(String xml, String name) {
        Matcher m = Pattern.compile("<(?:[\\w-]+:)?" + name + "[^>]*>(.*?)</(?:[\\w-]+:)?" + name + ">",
                Pattern.DOTALL).matcher(xml);
        if (!m.find()) return null;
        String v = m.group(1).trim();
        return v.isEmpty() ? null : v;
    }
}
