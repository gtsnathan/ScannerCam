package com.nathan.scannercam.scan;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Varredura completa da sub-rede local. */
public class NetScanner {

    public interface Listener {
        void onProgress(int done, int total, String phase);
        void onDeviceUpdated(Device d);
        void onFinished(Collection<Device> devices, boolean cancelled);
    }

    /** Portas testadas em cada IP. */
    public static final int[] PORTS = {
            80, 443, 554, 8554, 10554, 8000, 8080, 8081, 81, 88, 8899, 5000, 9000,
            37777, 34567, 22, 23, 53, 139, 445, 62078, 8008, 8009, 9100, 631, 1883, 6668
    };
    private static final int[] HTTP_PORTS = {80, 8080, 81, 88, 8081, 9000, 8000, 8899, 5000};
    private static final int[] RTSP_PORTS = {554, 8554, 10554};

    private final Map<String, Device> devices = new ConcurrentHashMap<>();
    private volatile boolean cancelled;
    private volatile ExecutorService pool;
    private String selfIp, gatewayIp;
    private Listener listener;

    public void cancel() {
        cancelled = true;
        ExecutorService p = pool;
        if (p != null) p.shutdownNow();
    }

    public boolean isCancelled() { return cancelled; }

    private Device get(String ip) {
        Device d = devices.get(ip);
        if (d == null) {
            Device n = new Device(ip);
            n.isSelf = ip.equals(selfIp);
            n.isGateway = ip.equals(gatewayIp);
            d = devices.putIfAbsent(ip, n);
            if (d == null) d = n;
        }
        return d;
    }

    private void update(Device d) {
        d.classify();
        listener.onDeviceUpdated(d);
    }

    public void run(String selfIp, int prefix, String gatewayIp, Listener l) {
        this.selfIp = selfIp;
        this.gatewayIp = gatewayIp;
        this.listener = l;
        try {
            scan(prefix);
        } catch (Throwable ignored) {
        }
        for (Device d : devices.values()) d.classify();
        l.onFinished(new ArrayList<>(devices.values()), cancelled);
    }

    private void scan(int prefix) throws InterruptedException {
        final List<String> hosts = hostsFor(selfIp, prefix);
        update(get(selfIp));
        if (gatewayIp != null) update(get(gatewayIp));

        // Descoberta multicast em paralelo com a varredura de portas
        Thread onvifT = new Thread(new Runnable() {
            public void run() {
                mergeOnvif(Discovery.onvif(Collections.singletonList(Discovery.MULTICAST), 3500));
            }
        });
        Thread ssdpT = new Thread(new Runnable() {
            public void run() {
                for (Discovery.SsdpResult r : Discovery.ssdp(3500)) {
                    if (cancelled || !inList(hosts, r.ip)) continue;
                    Device d = get(r.ip);
                    d.ssdpServer = r.server;
                    d.upnpName = r.friendlyName;
                    d.upnpManufacturer = r.manufacturer;
                    d.upnpModel = r.model;
                    update(d);
                }
            }
        });
        onvifT.start();
        ssdpT.start();

        // Fase 1: portas TCP
        pool = Executors.newFixedThreadPool(128);
        final int total = hosts.size() * PORTS.length;
        final AtomicInteger done = new AtomicInteger();
        for (final String host : hosts) {
            for (final int port : PORTS) {
                pool.execute(new Runnable() {
                    public void run() {
                        if (!cancelled) {
                            int r = Probes.tcp(host, port, 400);
                            if (r == Probes.OPEN) {
                                Device d = get(host);
                                d.addPort(port);
                                update(d);
                            } else if (r == Probes.REFUSED && !devices.containsKey(host)) {
                                update(get(host));
                            }
                        }
                        int n = done.incrementAndGet();
                        if (n % 40 == 0 || n == total) listener.onProgress(n, total, "Procurando aparelhos");
                    }
                });
            }
        }
        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.MINUTES);
        if (cancelled) return;

        // Tabela ARP (funciona em Androids mais antigos)
        for (Map.Entry<String, String> e : readArp().entrySet()) {
            if (!inList(hosts, e.getKey())) continue;
            Device d = get(e.getKey());
            d.mac = e.getValue();
            d.macVendor = ouiVendor(e.getValue());
            update(d);
        }

        onvifT.join(5000);
        ssdpT.join(8000);

        // ONVIF direto em cada aparelho (algumas câmeras ignoram multicast)
        List<String> alive = new ArrayList<>(devices.keySet());
        alive.remove(selfIp);
        if (!alive.isEmpty() && !cancelled) {
            listener.onProgress(0, 1, "Perguntando às câmeras (ONVIF)");
            mergeOnvif(Discovery.onvif(alive, 2000));
        }
        if (cancelled) return;

        // Fase 2: identificar cada aparelho
        final List<Device> list = new ArrayList<>(devices.values());
        final AtomicInteger done2 = new AtomicInteger();
        pool = Executors.newFixedThreadPool(24);
        for (final Device d : list) {
            pool.execute(new Runnable() {
                public void run() {
                    if (!cancelled && !d.isSelf) details(d);
                    int n = done2.incrementAndGet();
                    listener.onProgress(n, list.size(), "Identificando aparelhos");
                }
            });
        }
        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.MINUTES);
    }

    private void mergeOnvif(List<Discovery.OnvifResult> results) {
        for (Discovery.OnvifResult r : results) {
            if (cancelled || r.ip.equals(selfIp)) continue;
            Device d = get(r.ip);
            d.onvif = true;
            if (r.name != null) d.onvifName = r.name;
            if (r.hardware != null) d.onvifHardware = r.hardware;
            if (r.xaddrs != null) d.onvifXAddrs = r.xaddrs;
            update(d);
        }
    }

    private void details(Device d) {
        try {
            String h = InetAddress.getByName(d.ip).getCanonicalHostName();
            if (h != null && !h.equals(d.ip)) d.hostname = h;
        } catch (Exception ignored) {}

        int httpFound = 0;
        for (int p : HTTP_PORTS) {
            if (cancelled || httpFound >= 3) break;
            if (!d.hasPort(p)) continue;
            Probes.HttpInfo h = Probes.http(d.ip, p, 1800);
            if (h == null) continue;
            httpFound++;
            if (d.httpPort == 0) {
                d.httpPort = p;
                d.httpServer = h.server;
                d.httpTitle = h.title;
                d.httpRealm = h.realm;
                d.httpLocation = h.location;
            } else {
                if (d.httpServer == null) d.httpServer = h.server;
                if (d.httpTitle == null) d.httpTitle = h.title;
                if (d.httpRealm == null) d.httpRealm = h.realm;
            }
            d.addFingerprint(h.raw);
        }
        if (d.httpPort == 0 && d.hasPort(443)) d.httpPort = 443;

        for (int p : RTSP_PORTS) {
            if (cancelled) break;
            if (!d.hasPort(p)) continue;
            Probes.RtspInfo r = Probes.rtsp(d.ip, p, 1800);
            if (r != null) {
                d.rtspConfirmed = true;
                d.rtspPort = p;
                d.rtspServer = r.server;
                break;
            }
        }
        update(d);
    }

    // ---------------- utilidades ----------------

    private static boolean inList(List<String> hosts, String ip) {
        return hosts.contains(ip);
    }

    /** Lista de IPs da sub-rede (no máximo uma /24, ou seja, 254 endereços). */
    public static List<String> hostsFor(String ip, int prefix) {
        List<String> out = new ArrayList<>();
        String[] p = ip.split("\\.");
        long v = 0;
        for (String s : p) v = (v << 8) | (Integer.parseInt(s) & 0xff);
        if (prefix < 24 || prefix > 30) prefix = 24;
        long mask = (0xffffffffL << (32 - prefix)) & 0xffffffffL;
        long net = v & mask;
        long bcast = net | (~mask & 0xffffffffL);
        for (long a = net + 1; a < bcast; a++) {
            out.add(((a >> 24) & 0xff) + "." + ((a >> 16) & 0xff) + "." + ((a >> 8) & 0xff) + "." + (a & 0xff));
        }
        return out;
    }

    static Map<String, String> readArp() {
        Map<String, String> out = new HashMap<>();
        try {
            BufferedReader r = new BufferedReader(new FileReader("/proc/net/arp"));
            String line = r.readLine();
            while ((line = r.readLine()) != null) {
                String[] c = line.trim().split("\\s+");
                if (c.length >= 4 && !c[3].equals("00:00:00:00:00:00") && !c[2].equals("0x0")) {
                    out.put(c[0], c[3].toUpperCase(Locale.ROOT));
                }
            }
            r.close();
        } catch (Exception ignored) {}
        if (out.isEmpty()) {
            try {
                Process pr = Runtime.getRuntime().exec(new String[]{"ip", "neigh", "show"});
                BufferedReader r = new BufferedReader(new InputStreamReader(pr.getInputStream()));
                String line;
                while ((line = r.readLine()) != null) {
                    String[] c = line.trim().split("\\s+");
                    for (int i = 0; i < c.length - 1; i++) {
                        if (c[i].equals("lladdr")) out.put(c[0], c[i + 1].toUpperCase(Locale.ROOT));
                    }
                }
                r.close();
                pr.destroy();
            } catch (Exception ignored) {}
        }
        return out;
    }

    private static final String[][] OUI = {
            {"44:19:B6", "Hikvision"}, {"BC:AD:28", "Hikvision"}, {"C0:56:E3", "Hikvision"},
            {"4C:BD:8F", "Hikvision"}, {"28:57:BE", "Hikvision"}, {"54:C4:15", "Hikvision"},
            {"3C:EF:8C", "Dahua"}, {"90:02:A9", "Dahua"}, {"E0:50:8B", "Dahua"}, {"4C:11:BF", "Dahua"},
            {"9C:14:63", "Dahua"},
            {"24:0A:C4", "Espressif (ESP32/ESP8266)"}, {"30:AE:A4", "Espressif (ESP32/ESP8266)"},
            {"A4:CF:12", "Espressif (ESP32/ESP8266)"}, {"24:6F:28", "Espressif (ESP32/ESP8266)"},
            {"84:CC:A8", "Espressif (ESP32/ESP8266)"}, {"3C:71:BF", "Espressif (ESP32/ESP8266)"},
            {"B8:27:EB", "Raspberry Pi"}, {"DC:A6:32", "Raspberry Pi"}, {"E4:5F:01", "Raspberry Pi"}
    };

    static String ouiVendor(String mac) {
        if (mac == null || mac.length() < 8) return null;
        String pre = mac.substring(0, 8).toUpperCase(Locale.ROOT);
        for (String[] o : OUI) if (o[0].equals(pre)) return o[1];
        return null;
    }
}
