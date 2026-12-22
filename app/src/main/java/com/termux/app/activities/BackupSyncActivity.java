package com.termux.app.activities;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.util.Base64;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.termux.shared.termux.TermuxConstants;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Backup &amp; Sync: switch work between phone and laptop.
 *
 * The user's code + context (settings, agent state, workspace files) is
 * zipped and stored in the user's OWN private GitHub repo through the free
 * GitHub Contents API. Backup on one device, restore on the other — the
 * context travels with the code, so the agent never needs re-briefing.
 * Restore never deletes: the previous workspace is moved aside first.
 */
public class BackupSyncActivity extends AppCompatActivity {

    private static final String PREFS = "xyzide_backup_sync";
    private static final long MAX_ZIP_BYTES = 90L * 1024 * 1024; // Contents API limit is 100MB
    private EditText tokenField;
    private EditText repoField;
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Backup & Sync");
        title.setTextSize(24);
        root.addView(title);

        TextView help = new TextView(this);
        help.setText("Work on your laptop, continue on your phone — or the other way. "
                + "Your code and context are saved to your own private GitHub repo (free). "
                + "Create a token at github.com/settings/tokens with 'repo' access and paste it here. "
                + "On your laptop, clone the same repo to get everything.");
        root.addView(help);

        tokenField = new EditText(this);
        tokenField.setHint("GitHub token");
        tokenField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        tokenField.setText(prefs.getString("token", ""));
        root.addView(tokenField);

        repoField = new EditText(this);
        repoField.setHint("Backup repo name");
        repoField.setText(prefs.getString("repo", "xyzide-backup"));
        root.addView(repoField);

        Button backup = new Button(this);
        backup.setText("Backup now (upload code + context)");
        backup.setOnClickListener(v -> run(true));
        root.addView(backup);

        Button restore = new Button(this);
        restore.setText("Restore here (download code + context)");
        restore.setOnClickListener(v -> run(false));
        root.addView(restore);

        status = new TextView(this);
        status.setText(prefs.getString("last_status", ""));
        root.addView(status);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    private void setStatus(String msg) {
        runOnUiThread(() -> {
            status.setText(msg);
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("last_status", msg).apply();
        });
    }

    private void run(boolean isBackup) {
        String token = tokenField.getText().toString().trim();
        String repo = repoField.getText().toString().trim();
        if (token.isEmpty() || repo.isEmpty()) {
            setStatus("Pehle GitHub token aur repo name dalo.");
            return;
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("token", token).putString("repo", repo).apply();
        setStatus(isBackup ? "Backup ban raha hai…" : "Restore ho raha hai…");
        new Thread(() -> {
            try {
                String user = githubUser(token);
                ensureRepo(token, user, repo);
                if (isBackup) backup(token, user, repo);
                else restore(token, user, repo);
            } catch (Exception e) {
                setStatus("Fail: " + e.getMessage());
            }
        }).start();
    }

    // ---- GitHub API (free, Contents API) ----

    private String githubUser(String token) throws Exception {
        JSONObject me = new JSONObject(http("GET", "https://api.github.com/user", token, null));
        return me.getString("login");
    }

    private void ensureRepo(String token, String user, String repo) throws Exception {
        try {
            http("GET", "https://api.github.com/repos/" + user + "/" + repo, token, null);
        } catch (Exception notFound) {
            JSONObject body = new JSONObject();
            body.put("name", repo);
            body.put("private", true);
            body.put("description", "Xyz.IDE backup & sync — code + context, phone <-> laptop");
            body.put("auto_init", true);
            http("POST", "https://api.github.com/user/repos", token, body.toString());
        }
    }

    private void putFile(String token, String user, String repo, String path, byte[] data, String message) throws Exception {
        String sha = null;
        try {
            JSONObject existing = new JSONObject(http("GET",
                    "https://api.github.com/repos/" + user + "/" + repo + "/contents/" + path, token, null));
            sha = existing.optString("sha", null);
        } catch (Exception ignored) { /* new file */ }
        JSONObject body = new JSONObject();
        body.put("message", message);
        body.put("content", Base64.encodeToString(data, Base64.NO_WRAP));
        if (sha != null) body.put("sha", sha);
        http("PUT", "https://api.github.com/repos/" + user + "/" + repo + "/contents/" + path,
                token, body.toString());
    }

    private byte[] getFile(String token, String user, String repo, String path) throws Exception {
        JSONObject file = new JSONObject(http("GET",
                "https://api.github.com/repos/" + user + "/" + repo + "/contents/" + path, token, null));
        String downloadUrl = file.optString("download_url", "");
        if (!downloadUrl.isEmpty()) return httpBytes(downloadUrl, token);
        return Base64.decode(file.getString("content"), Base64.DEFAULT);
    }

    private String http(String method, String url, String token, String jsonBody) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setConnectTimeout(30000);
        c.setReadTimeout(120000);
        if (jsonBody != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = c.getOutputStream()) {
                out.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = c.getResponseCode();
        InputStream in = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        }
        if (code < 200 || code >= 300) throw new Exception("GitHub " + code + ": " + sb);
        return sb.toString();
    }

    private byte[] httpBytes(String url, String token) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setConnectTimeout(30000);
        c.setReadTimeout(180000);
        try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    // ---- Backup / restore ----

    private File workspaceDir() {
        File novus = new File("/storage/emulated/0/NOVUS IDE");
        if (novus.isDirectory()) return novus;
        return new File(TermuxConstants.TERMUX_HOME_DIR_PATH);
    }

    private void backup(String token, String user, String repo) throws Exception {
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
        // Context: device, time, app settings (never the token itself).
        JSONObject context = new JSONObject();
        context.put("device", android.os.Build.MODEL);
        context.put("backed_up_at", stamp);
        context.put("workspace", workspaceDir().getAbsolutePath());
        JSONObject settings = new JSONObject();
        for (Map.Entry<String, ?> e : getSharedPreferences(PREFS, MODE_PRIVATE).getAll().entrySet()) {
            if (!e.getKey().equals("token")) settings.put(e.getKey(), String.valueOf(e.getValue()));
        }
        context.put("settings", settings);
        putFile(token, user, repo, "xyzide-context.json",
                context.toString(2).getBytes(StandardCharsets.UTF_8), "context " + stamp);

        File zip = new File(getCacheDir(), "xyzide-workspace.zip");
        long[] total = {0};
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zip))) {
            zipDir(zos, workspaceDir(), "", total);
        }
        if (zip.length() > MAX_ZIP_BYTES) {
            throw new Exception("Workspace 90MB se bada hai (" + (zip.length() / 1048576)
                    + "MB) — bade folders hata kar phir backup karo.");
        }
        byte[] data = readAll(zip);
        putFile(token, user, repo, "xyzide-workspace.zip", data, "backup " + stamp);
        setStatus("Backup ho gaya ✓ " + stamp + " — repo: github.com/" + user + "/" + repo
                + "\nLaptop par ye repo clone karo, code + context mil jayega.");
    }

    private void restore(String token, String user, String repo) throws Exception {
        byte[] context = getFile(token, user, repo, "xyzide-context.json");
        byte[] zipData = getFile(token, user, repo, "xyzide-workspace.zip");
        File target = workspaceDir();
        // Never delete: move the current workspace aside first.
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        File aside = new File(target.getParentFile(), target.getName() + "-before-restore-" + stamp);
        if (target.isDirectory() && target.list() != null && target.list().length > 0) {
            if (!target.renameTo(aside)) throw new Exception("Purana workspace side nahi ho paya, restore roka.");
        }
        target.mkdirs();
        try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(zipData))) {
            ZipEntry entry;
            byte[] buf = new byte[65536];
            while ((entry = zis.getNextEntry()) != null) {
                File out = new File(target, entry.getName());
                // Zip-slip guard: stay inside the workspace.
                if (!out.getCanonicalPath().startsWith(target.getCanonicalPath())) continue;
                if (entry.isDirectory()) { out.mkdirs(); continue; }
                out.getParentFile().mkdirs();
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    int n;
                    while ((n = zis.read(buf)) > 0) fos.write(buf, 0, n);
                }
            }
        }
        new File(target, "xyzide-context.json").getParentFile().mkdirs();
        try (FileOutputStream fos = new FileOutputStream(new File(target, "xyzide-context.json"))) {
            fos.write(context);
        }
        setStatus("Restore ho gaya ✓ Code + context aa gaya. Purana kaam yahan safe hai: "
                + aside.getAbsolutePath());
    }

    private void zipDir(ZipOutputStream zos, File dir, String prefix, long[] total) throws Exception {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String name = f.getName();
            if (name.equals(".git") || name.equals("node_modules") || name.equals(".gradle")) continue;
            String path = prefix.isEmpty() ? name : prefix + "/" + name;
            if (f.isDirectory()) {
                zipDir(zos, f, path, total);
            } else {
                total[0] += f.length();
                if (total[0] > MAX_ZIP_BYTES) return;
                zos.putNextEntry(new ZipEntry(path));
                try (FileInputStream in = new FileInputStream(f)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
                }
                zos.closeEntry();
            }
        }
    }

    private byte[] readAll(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
