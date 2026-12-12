package com.nathan.scannercam.scan;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/** Um dispositivo encontrado na rede e tudo que descobrimos sobre ele. */
public class Device {

    public final String ip;
    public volatile boolean isSelf, isGateway;

    public volatile String hostname, mac, macVendor;
    public volatile String httpServer, httpTitle, httpRealm, httpLocation;
    public volatile int httpPort;
    public volatile String rtspServer;
    public volatile int rtspPort;
    public volatile boolean rtspConfirmed;
    public volatile boolean onvif;
    public volatile String onvifName, onvifHardware, onvifXAddrs;
    public volatile String ssdpServer, upnpName, upnpManufacturer, upnpModel;

    private final StringBuilder fingerprint = new StringBuilder();
    private final TreeSet<Integer> ports = new TreeSet<>();
    private final List<String> reasons = new ArrayList<>();

    private int score;
    private String vendor;
    private String type = "Dispositivo";

    public Device(String ip) {
        this.ip = ip;
    }

    // ---------- dados thread-safe ----------

    public synchronized void addPort(int p) { ports.add(p); }

    public synchronized boolean hasPort(int p) { return ports.contains(p); }

    public synchronized List<Integer> ports() { return new ArrayList<>(ports); }

    public synchronized List<String> reasons() { return new ArrayList<>(reasons); }

    public synchronized void addFingerprint(String s) {
        if (s == null || fingerprint.length() > 40000) return;
        fingerprint.append(' ').append(s.toLowerCase(Locale.ROOT));
    }

    public synchronized int score() { return score; }

    public synchronized String vendor() { return vendor; }

    public synchronized String type() { return type; }

    public synchronized boolean isCamera() { return !isSelf && score >= 3; }

    public synchronized boolean maybeCamera() { return !isSelf && score == 2; }

    public int lastOctet() {
        try { return Integer.parseInt(ip.substring(ip.lastIndexOf('.') + 1)); }
        catch (Exception e) { return 999; }
    }

    // ---------- classificação ----------

    /** palavra-chave, marca, peso */
    private static final Object[][] KEYWORDS = {
            {"hikvision", "Hikvision", 5}, {"dnvrs-webs", "Hikvision", 5}, {"app-webs", "Hikvision", 4},
            {"doc/page/login.asp", "Hikvision", 5}, {"ezviz", "EZVIZ", 5},
            {"dahua", "Dahua", 5}, {"intelbras", "Intelbras", 5}, {"imou", "Imou", 5},
            {"yoosee", "Yoosee", 5}, {"gwell", "Yoosee", 4}, {"camhi", "CamHi", 5}, {"v380", "V380", 5},
            {"xmeye", "XMEye/iCSee", 5}, {"icsee", "XMEye/iCSee", 5}, {"netsurveillance", "XMEye/iCSee", 5},
            {"uc-httpd", "XMEye/iCSee", 4}, {"vstarcam", "VStarcam", 5}, {"hipcam", "Hipcam", 5},
            {"reolink", "Reolink", 5}, {"foscam", "Foscam", 5}, {"amcrest", "Amcrest", 5},
            {"tapo", "TP-Link Tapo", 4}, {"wyze", "Wyze", 5}, {"axis communications", "Axis", 5},
            {"networkvideotransmitter", "Câmera ONVIF", 4}, {"network camera", "Câmera IP", 4},
            {"ip camera", "Câmera IP", 4}, {"ipcam", "Câmera IP", 4}, {"netcam", "Câmera IP", 4},
            {"webcam", "Webcam", 3}, {"camera", "Câmera IP", 3}, {"câmera", "Câmera IP", 3},
            {"nvr", "Gravador NVR", 3}, {"dvr", "Gravador DVR", 3}, {"jaws", "Câmera IP", 2},
            {"goahead", null, 1}
    };

    private void add(int pts, String why) {
        score += pts;
        reasons.add(why);
    }

    public synchronized void classify() {
        score = 0;
        reasons.clear();
        vendor = macVendor != null && !macVendor.startsWith("Espressif") && !macVendor.startsWith("Raspberry") ? macVendor : null;

        StringBuilder all = new StringBuilder(fingerprint);
        for (String s : new String[]{hostname, httpServer, httpTitle, httpRealm, httpLocation, rtspServer,
                onvifName, onvifHardware, ssdpServer, upnpName, upnpManufacturer, upnpModel}) {
            if (s != null) all.append(' ').append(s.toLowerCase(Locale.ROOT));
        }
        String fp = all.toString();

        if (onvif) add(5, "Respondeu ao ONVIF (protocolo padrão de câmeras)");
        if (rtspConfirmed) add(4, "Servidor de vídeo RTSP ativo na porta " + rtspPort);
        else if (ports.contains(554) || ports.contains(8554) || ports.contains(10554)) add(2, "Porta de vídeo RTSP aberta");
        if (ports.contains(37777)) { add(4, "Porta 37777 (padrão Dahua/Intelbras)"); if (vendor == null) vendor = "Dahua/Intelbras"; }
        if (ports.contains(34567)) { add(4, "Porta 34567 (padrão XMEye/iCSee)"); if (vendor == null) vendor = "XMEye/iCSee"; }
        if (ports.contains(8000) && ports.contains(554)) add(1, "Porta 8000 (SDK Hikvision)");
        if (macVendor != null && isCameraOui(macVendor)) add(3, "MAC de fabricante de câmeras (" + macVendor + ")");

        List<String> seen = new ArrayList<>();
        for (Object[] k : KEYWORDS) {
            String kw = (String) k[0];
            String brand = (String) k[1];
            if (!has(fp, kw)) continue;
            String key = brand == null ? kw : brand;
            if (seen.contains(key)) continue;
            seen.add(key);
            add((Integer) k[2], "Identificação contém \"" + kw + "\"");
            if (vendor == null && brand != null && !brand.startsWith("Câmera") && !brand.startsWith("Gravador")) vendor = brand;
        }
        if (vendor == null && upnpManufacturer != null) vendor = upnpManufacturer;
        if (vendor == null && macVendor != null) vendor = macVendor;

        boolean cam = !isSelf && score >= 3;
        if (isSelf) type = "Este celular";
        else if (cam) type = (has(fp, "nvr") || has(fp, "dvr")) ? "Gravador (NVR/DVR)" : "Câmera";
        else if (isGateway) type = "Roteador";
        else if (score == 2) type = "Possível câmera";
        else if (ports.contains(62078)) type = "iPhone / iPad";
        else if (ports.contains(8008) || ports.contains(8009)) type = "Chromecast / TV";
        else if (ports.contains(9100) || ports.contains(631)) type = "Impressora";
        else if (ports.contains(445) || ports.contains(139)) type = "Computador";
        else if (ports.contains(6668)) type = "Tomada/lâmpada inteligente (Tuya)";
        else if (ports.contains(1883)) type = "Dispositivo IoT (MQTT)";
        else if (macVendor != null && macVendor.startsWith("Espressif")) type = "ESP32 / ESP8266";
        else if (fp.contains("router") || fp.contains("roteador") || fp.contains("openwrt") || fp.contains("repeater")) type = "Roteador / Repetidor";
        else if (fp.contains("android")) type = "Android";
        else if (ports.contains(22)) type = "Servidor / Linux";
        else type = "Dispositivo";
    }

    /** Palavras curtas só contam inteiras (evita "dnvrs" virar "nvr"). */
    private static boolean has(String fp, String kw) {
        if (kw.length() > 5) return fp.contains(kw);
        return java.util.regex.Pattern.compile("(^|[^a-z0-9])" + java.util.regex.Pattern.quote(kw) + "([^a-z0-9]|$)").matcher(fp).find();
    }

    private static boolean isCameraOui(String v) {
        return v.equals("Hikvision") || v.equals("Dahua");
    }

    // ---------- exibição ----------

    public String displayName() {
        String v = vendor();
        if (onvifName != null) return onvifName;
        if (upnpName != null) return upnpName;
        if (hostname != null) return hostname;
        if (v != null) return v + " • " + type();
        return type();
    }

    public static String portName(int p) {
        switch (p) {
            case 21: return "FTP";
            case 22: return "SSH";
            case 23: return "Telnet";
            case 53: return "DNS";
            case 80: return "Web";
            case 81: case 88: case 8080: case 8081: case 9000: return "Web alt.";
            case 139: case 445: return "Compart. Windows";
            case 443: return "Web seguro";
            case 554: case 8554: case 10554: return "RTSP vídeo";
            case 631: return "Impressão";
            case 1883: return "MQTT";
            case 5000: return "ONVIF/Yoosee";
            case 6668: return "Tuya";
            case 8000: return "Hikvision SDK";
            case 8008: case 8009: return "Chromecast";
            case 8899: return "ONVIF";
            case 9100: return "Impressora";
            case 34567: return "XMEye";
            case 37777: return "Dahua";
            case 62078: return "Apple";
            default: return "";
        }
    }

    /** Endereços RTSP mais prováveis para abrir no VLC / Sentinela. */
    public List<String> rtspHints() {
        List<String> out = new ArrayList<>();
        int p = rtspPort > 0 ? rtspPort : 554;
        String base = "rtsp://USUARIO:SENHA@" + ip + ":" + p;
        String v = vendor() == null ? "" : vendor().toLowerCase(Locale.ROOT);
        String fp;
        synchronized (this) { fp = fingerprint.toString(); }
        if (v.contains("yoosee") || fp.contains("yoosee") || hasPort(5000)) {
            out.add("rtsp://admin:SENHA@" + ip + ":" + p + "/onvif1   (Yoosee)");
        }
        if (v.contains("hikvision") || v.contains("ezviz")) {
            out.add(base + "/Streaming/Channels/101   (Hikvision)");
        }
        if (v.contains("dahua") || v.contains("intelbras") || v.contains("imou")) {
            out.add(base + "/cam/realmonitor?channel=1&subtype=0   (Dahua/Intelbras)");
        }
        if (v.contains("xmeye") || v.contains("icsee")) {
            out.add("rtsp://" + ip + ":" + p + "/user=admin&password=SENHA&channel=1&stream=0.sdp   (XMEye)");
        }
        if (v.contains("tapo")) out.add(base + "/stream1   (Tapo)");
        if (v.contains("reolink")) out.add(base + "/h264Preview_01_main   (Reolink)");
        if (out.isEmpty()) {
            out.add(base + "/onvif1");
            out.add(base + "/live/ch0");
            out.add(base + "/11");
            out.add(base + "/Streaming/Channels/101");
            out.add(base + "/cam/realmonitor?channel=1&subtype=0");
        }
        return out;
    }

    public String report() {
        StringBuilder b = new StringBuilder();
        b.append("IP: ").append(ip).append('\n');
        b.append("Tipo: ").append(type()).append('\n');
        if (vendor() != null) b.append("Fabricante: ").append(vendor()).append('\n');
        if (hostname != null) b.append("Nome na rede: ").append(hostname).append('\n');
        if (onvifName != null) b.append("Nome ONVIF: ").append(onvifName).append('\n');
        if (onvifHardware != null) b.append("Modelo ONVIF: ").append(onvifHardware).append('\n');
        if (upnpName != null) b.append("Nome UPnP: ").append(upnpName).append('\n');
        if (upnpManufacturer != null || upnpModel != null)
            b.append("UPnP: ").append(nz(upnpManufacturer)).append(' ').append(nz(upnpModel)).append('\n');
        if (mac != null) b.append("MAC: ").append(mac).append(macVendor != null ? " (" + macVendor + ")" : "").append('\n');

        List<Integer> ps = ports();
        if (!ps.isEmpty()) {
            b.append("Portas abertas: ");
            for (int i = 0; i < ps.size(); i++) {
                int p = ps.get(i);
                String n = portName(p);
                b.append(p).append(n.isEmpty() ? "" : " (" + n + ")");
                if (i < ps.size() - 1) b.append(", ");
            }
            b.append('\n');
        }
        if (httpServer != null) b.append("Servidor web: ").append(httpServer).append('\n');
        if (httpTitle != null) b.append("Título da página: ").append(httpTitle).append('\n');
        if (httpRealm != null) b.append("Login pede: ").append(httpRealm).append('\n');
        if (rtspServer != null) b.append("Servidor RTSP: ").append(rtspServer).append('\n');
        if (ssdpServer != null) b.append("SSDP: ").append(ssdpServer).append('\n');
        if (onvifXAddrs != null) b.append("Endereço ONVIF: ").append(onvifXAddrs).append('\n');

        List<String> rs = reasons();
        if (!rs.isEmpty()) {
            b.append("\nPor que parece câmera:\n");
            for (String r : rs) b.append(" • ").append(r).append('\n');
        }
        if (isCamera() || maybeCamera()) {
            b.append("\nLinks RTSP prováveis (troque usuário/senha):\n");
            for (String h : rtspHints()) b.append(" ").append(h).append('\n');
        }
        return b.toString().trim();
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
