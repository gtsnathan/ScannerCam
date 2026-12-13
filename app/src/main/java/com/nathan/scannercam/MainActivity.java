package com.nathan.scannercam;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.nathan.scannercam.scan.Device;
import com.nathan.scannercam.scan.NetScanner;

import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity implements NetScanner.Listener {

    private static final int BG = 0xFF0B1220, CARD = 0xFF131D33, TEXT = 0xFFE5E7EB, MUTED = 0xFF94A3B8,
            GREEN = 0xFF22C55E, ORANGE = 0xFFF59E0B, BORDER = 0xFF23314F;

    private final Map<String, Device> devices = new LinkedHashMap<>();
    private final List<Device> shown = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean refreshPending;

    private TextView netInfo, status, summary;
    private ProgressBar progress;
    private Button scanBtn, shareBtn;
    private CheckBox onlyCams;
    private DeviceAdapter adapter;

    private NetScanner scanner;
    private String selfIp, gatewayIp;
    private int prefix = 24;
    private long startedAt;
    private WifiManager.MulticastLock mlock;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        buildUi();
        readNetwork();
    }

    // ---------------- interface ----------------

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(int sizeSp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable round(int fill, int stroke, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(20), dp(16), dp(8));

        TextView title = text(24, TEXT, true);
        title.setText("Scanner de Rede");
        root.addView(title);

        TextView sub = text(13, GREEN, false);
        sub.setText("Encontra aparelhos no Wi-Fi e identifica câmeras");
        root.addView(sub);

        netInfo = text(13, MUTED, false);
        netInfo.setPadding(0, dp(10), 0, dp(10));
        root.addView(netInfo);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        scanBtn = new Button(this);
        scanBtn.setText("Escanear rede");
        scanBtn.setTextColor(Color.BLACK);
        scanBtn.setTypeface(Typeface.DEFAULT_BOLD);
        scanBtn.setAllCaps(false);
        scanBtn.setBackground(round(GREEN, 0, 12));
        scanBtn.setOnClickListener(v -> toggleScan());
        row.addView(scanBtn, new LinearLayout.LayoutParams(0, dp(50), 1f));

        shareBtn = new Button(this);
        shareBtn.setText("Enviar");
        shareBtn.setTextColor(TEXT);
        shareBtn.setAllCaps(false);
        shareBtn.setBackground(round(CARD, BORDER, 12));
        shareBtn.setOnClickListener(v -> share());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(96), dp(50));
        lp.leftMargin = dp(10);
        row.addView(shareBtn, lp);
        root.addView(row);

        onlyCams = new CheckBox(this);
        onlyCams.setText("Mostrar só câmeras");
        onlyCams.setTextColor(TEXT);
        onlyCams.setButtonTintList(android.content.res.ColorStateList.valueOf(ORANGE));
        onlyCams.setOnCheckedChangeListener((c, on) -> refresh());
        onlyCams.setPadding(0, dp(6), 0, dp(6));
        root.addView(onlyCams);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
        progress.setMax(100);
        root.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)));

        status = text(12, MUTED, false);
        status.setText("Toque em Escanear rede para começar");
        status.setPadding(0, dp(4), 0, 0);
        root.addView(status);

        summary = text(15, TEXT, true);
        summary.setPadding(0, dp(10), 0, dp(6));
        root.addView(summary);

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(dp(8));
        list.setSelector(android.R.color.transparent);
        adapter = new DeviceAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> showDetails(shown.get(pos)));
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView foot = text(11, MUTED, false);
        foot.setText("Use só em redes suas ou com permissão do dono.");
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(0, dp(6), 0, 0);
        root.addView(foot);

        setContentView(root);
    }

    // ---------------- rede ----------------

    private boolean readNetwork() {
        selfIp = null;
        gatewayIp = null;
        String kind = "Rede";
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n != null) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps != null) {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) kind = "Wi-Fi";
                    else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) kind = "Cabo";
                    else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) kind = "Dados móveis";
                }
                LinkProperties lp = cm.getLinkProperties(n);
                if (lp != null) {
                    for (LinkAddress la : lp.getLinkAddresses()) {
                        if (la.getAddress() instanceof Inet4Address) {
                            selfIp = la.getAddress().getHostAddress();
                            prefix = la.getPrefixLength();
                            break;
                        }
                    }
                    for (RouteInfo r : lp.getRoutes()) {
                        if (r.isDefaultRoute() && r.getGateway() instanceof Inet4Address) {
                            gatewayIp = r.getGateway().getHostAddress();
                            break;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}

        if (selfIp == null || kind.equals("Dados móveis")) {
            netInfo.setText("Sem rede local. Conecte o celular ao Wi-Fi que quer escanear.");
            netInfo.setTextColor(ORANGE);
            selfIp = null;
            return false;
        }
        netInfo.setTextColor(MUTED);
        netInfo.setText(kind + "  •  Seu IP " + selfIp + "/" + prefix
                + (gatewayIp != null ? "  •  Roteador " + gatewayIp : ""));
        return true;
    }

    // ---------------- varredura ----------------

    private void toggleScan() {
        if (scanner != null) {
            scanner.cancel();
            status.setText("Parando…");
            return;
        }
        if (!readNetwork()) {
            Toast.makeText(this, "Conecte ao Wi-Fi primeiro", Toast.LENGTH_SHORT).show();
            return;
        }
        devices.clear();
        refresh();
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            mlock = wm.createMulticastLock("scannercam");
            mlock.setReferenceCounted(false);
            mlock.acquire();
        } catch (Exception ignored) {}
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        scanBtn.setText("Parar");
        scanBtn.setBackground(round(ORANGE, 0, 12));
        progress.setProgress(0);
        startedAt = System.currentTimeMillis();
        final NetScanner s = new NetScanner();
        scanner = s;
        final String ip = selfIp, gw = gatewayIp;
        final int pf = prefix;
        new Thread(() -> s.run(ip, pf, gw, this), "scanner").start();
    }

    @Override
    public void onProgress(int done, int total, String phase) {
        ui.post(() -> {
            if (scanner == null) return;
            progress.setMax(Math.max(total, 1));
            progress.setProgress(done);
            int pct = total > 0 ? done * 100 / total : 0;
            status.setText(phase + "… " + pct + "%");
        });
    }

    @Override
    public void onDeviceUpdated(Device d) {
        ui.post(() -> {
            devices.put(d.ip, d);
            scheduleRefresh();
        });
    }

    @Override
    public void onFinished(Collection<Device> all, boolean cancelled) {
        ui.post(() -> {
            for (Device d : all) devices.put(d.ip, d);
            scanner = null;
            if (mlock != null) try { mlock.release(); } catch (Exception ignored) {}
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            scanBtn.setText("Escanear de novo");
            scanBtn.setBackground(round(GREEN, 0, 12));
            progress.setProgress(progress.getMax());
            long secs = (System.currentTimeMillis() - startedAt) / 1000;
            status.setText((cancelled ? "Interrompido" : "Concluído") + " em " + secs + " s. Toque num aparelho para ver detalhes.");
            refresh();
        });
    }

    private void scheduleRefresh() {
        if (refreshPending) return;
        refreshPending = true;
        ui.postDelayed(() -> { refreshPending = false; refresh(); }, 300);
    }

    private static int rank(Device d) {
        if (d.isCamera()) return 0;
        if (d.maybeCamera()) return 1;
        if (d.isGateway) return 2;
        if (d.isSelf) return 3;
        return 4;
    }

    private void refresh() {
        shown.clear();
        int cams = 0;
        for (Device d : devices.values()) {
            if (d.isCamera()) cams++;
            if (!onlyCams.isChecked() || d.isCamera() || d.maybeCamera()) shown.add(d);
        }
        Collections.sort(shown, new Comparator<Device>() {
            public int compare(Device a, Device b) {
                int r = Integer.compare(rank(a), rank(b));
                return r != 0 ? r : Integer.compare(a.lastOctet(), b.lastOctet());
            }
        });
        adapter.notifyDataSetChanged();
        int n = devices.size();
        summary.setText(n == 0 ? "" : n + (n == 1 ? " aparelho" : " aparelhos") + "  •  "
                + cams + (cams == 1 ? " câmera" : " câmeras"));
    }

    // ---------------- detalhes / compartilhar ----------------

    private void showDetails(final Device d) {
        TextView t = text(14, TEXT, false);
        t.setTextIsSelectable(true);
        t.setText(d.report());
        t.setPadding(dp(20), dp(12), dp(20), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);

        AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(icon(d) + "  " + d.displayName())
                .setView(sv)
                .setNegativeButton("Fechar", null);
        if (d.httpPort > 0) {
            b.setPositiveButton("Abrir painel", (dlg, w) -> {
                String scheme = d.httpPort == 443 ? "https://" : "http://";
                String url = scheme + d.ip + (d.httpPort == 80 || d.httpPort == 443 ? "" : ":" + d.httpPort);
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
                catch (Exception e) { Toast.makeText(this, url, Toast.LENGTH_LONG).show(); }
            });
        }
        if (d.isCamera() || d.maybeCamera()) {
            b.setNeutralButton("Copiar RTSP", (dlg, w) -> {
                String link = d.rtspHints().get(0).split("\\s{2,}")[0].trim();
                ClipboardManager cb = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cb.setPrimaryClip(ClipData.newPlainText("RTSP", link));
                Toast.makeText(this, "Copiado: " + link, Toast.LENGTH_LONG).show();
            });
        }
        b.show();
    }

    private void share() {
        if (devices.isEmpty()) {
            Toast.makeText(this, "Faça uma varredura primeiro", Toast.LENGTH_SHORT).show();
            return;
        }
        StringBuilder sb = new StringBuilder("Relatório da rede " + (selfIp != null ? selfIp + "/" + prefix : "") + "\n");
        sb.append(summary.getText()).append("\n\n");
        List<Device> all = new ArrayList<>(devices.values());
        Collections.sort(all, (a, b) -> {
            int r = Integer.compare(rank(a), rank(b));
            return r != 0 ? r : Integer.compare(a.lastOctet(), b.lastOctet());
        });
        for (Device d : all) sb.append(d.report()).append("\n\n────────\n\n");
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, sb.toString());
        startActivity(Intent.createChooser(i, "Enviar relatório"));
    }

    private static String icon(Device d) {
        String t = d.type();
        if (d.isCamera()) return t.startsWith("Gravador") ? "📼" : "📷";
        if (d.maybeCamera()) return "❔";
        if (t.equals("Este celular") || t.startsWith("iPhone") || t.equals("Android")) return "📱";
        if (t.startsWith("Roteador")) return "📡";
        if (t.startsWith("Chromecast")) return "📺";
        if (t.equals("Impressora")) return "🖨️";
        if (t.equals("Computador")) return "💻";
        if (t.startsWith("Tomada")) return "💡";
        if (t.startsWith("ESP32") || t.startsWith("Dispositivo IoT")) return "🔌";
        if (t.startsWith("Servidor")) return "🖥️";
        return "🔹";
    }

    @Override
    protected void onDestroy() {
        if (scanner != null) scanner.cancel();
        if (mlock != null) try { mlock.release(); } catch (Exception ignored) {}
        super.onDestroy();
    }

    // ---------------- lista ----------------

    private class DeviceAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int i) { return shown.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int pos, View convert, ViewGroup parent) {
            Holder h;
            if (convert == null) {
                h = new Holder();
                LinearLayout card = new LinearLayout(MainActivity.this);
                card.setOrientation(LinearLayout.HORIZONTAL);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setPadding(dp(14), dp(12), dp(14), dp(12));

                h.icon = text(26, TEXT, false);
                h.icon.setPadding(0, 0, dp(12), 0);
                card.addView(h.icon);

                LinearLayout col = new LinearLayout(MainActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                h.title = text(15, TEXT, true);
                h.title.setSingleLine(true);
                h.sub = text(13, MUTED, false);
                h.ports = text(12, MUTED, false);
                col.addView(h.title);
                col.addView(h.sub);
                col.addView(h.ports);
                card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                h.badge = text(11, Color.BLACK, true);
                h.badge.setPadding(dp(8), dp(3), dp(8), dp(3));
                card.addView(h.badge);

                card.setTag(h);
                convert = card;
            } else {
                h = (Holder) convert.getTag();
            }
            Device d = shown.get(pos);
            boolean cam = d.isCamera(), maybe = d.maybeCamera();
            convert.setBackground(round(CARD, cam ? ORANGE : (maybe ? 0xFF8A6A2A : BORDER), 14));
            h.icon.setText(icon(d));
            h.title.setText(d.displayName());
            String v = d.vendor();
            h.sub.setText(d.ip + "  •  " + d.type() + (v != null && !d.displayName().startsWith(v) ? "  •  " + v : ""));
            List<Integer> ps = d.ports();
            if (ps.isEmpty()) {
                h.ports.setText(d.isSelf ? "você está aqui" : "sem portas abertas conhecidas");
            } else {
                StringBuilder sb = new StringBuilder("Portas: ");
                for (int i = 0; i < ps.size(); i++) sb.append(i == 0 ? "" : ", ").append(ps.get(i));
                h.ports.setText(sb);
            }
            if (cam || maybe) {
                h.badge.setVisibility(View.VISIBLE);
                h.badge.setText(cam ? "CÂMERA" : "TALVEZ");
                h.badge.setBackground(round(cam ? ORANGE : 0xFFB8925A, 0, 8));
            } else {
                h.badge.setVisibility(View.GONE);
            }
            return convert;
        }
    }

    private static class Holder {
        TextView icon, title, sub, ports, badge;
    }
}
