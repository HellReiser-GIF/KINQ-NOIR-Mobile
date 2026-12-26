package noir.qa.probe;

import android.app.Instrumentation;
import android.os.Bundle;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/** A separate app UID verifies neutral HTTP traffic without production app internals. */
public class Probe extends Instrumentation {
    private static final String ENDPOINT = "http://10.0.2.2:8998/health";
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }
    @Override public void onStart() {
        Bundle result = new Bundle();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(ENDPOINT).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Cache-Control", "no-cache");
            int code = conn.getResponseCode();
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            try (InputStream input = conn.getInputStream()) {
                byte[] buf = new byte[128];
                for (int n; (n = input.read(buf)) != -1;) {
                    if (data.size() + n > 1024) throw new IllegalStateException("Response too large");
                    data.write(buf, 0, n);
                }
            }
            if (code != 200 || !"NOIR_QA_LOCAL_OK\n".equals(new String(data.toByteArray(), StandardCharsets.US_ASCII)))
                throw new IllegalStateException("Unexpected local test response " + code);
            result.putString("qa", "NOIR_QA_LOCAL_OK");
            finish(-1, result);
        } catch (Exception e) {
            result.putString("qa", "FAIL " + e.getClass().getName() + ": " + e.getMessage());
            finish(0, result);
        } finally { if (conn != null) conn.disconnect(); }
    }
}
