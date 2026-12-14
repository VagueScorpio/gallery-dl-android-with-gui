import com.gallerydl.android.util.Formatters;
import java.util.List;

/**
 * Local standalone JVM verification harness for Formatters.kt.
 * Tests compiled Formatters.class directly without modifying app sources.
 */
public class FormattersRedTeamHarness {
    public static void main(String[] args) {
        System.out.println("=== K1: Quadratic O(N^2) CPU stall in trimTrailingUrlPunctuation ===");
        int[] sizes = {2000, 5000, 10000, 20000, 40000, 100000};
        for (int n : sizes) {
            String payload = "https://example.com/" + ")".repeat(n);
            long t0 = System.nanoTime();
            List<String> out = Formatters.INSTANCE.extractUrlsFromText(payload);
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            System.out.printf("N=%d -> %d ms (extracted=%d, len=%d)%n",
                n, elapsedMs, out.size(), out.isEmpty() ? 0 : out.get(0).length());
        }

        System.out.println("\n=== K2: Non-HTTP / arbitrary schemes accepted by extractUrlsFromText ===");
        String nonHttp = String.join("\n",
            "file:///data/data/com.gallerydl.android/databases/gallery_dl_android.db",
            "content://com.android.providers.media.documents/document/image:42",
            "javascript://comment%0aalert(1)",
            "ftp://example.com/archive.zip",
            "Note: check foo://bar inside plain prose"
        );
        List<String> accepted = Formatters.INSTANCE.extractUrlsFromText(nonHttp);
        System.out.println("Accepted count: " + accepted.size());
        for (String u : accepted) {
            System.out.println("  ACCEPTED: " + u);
        }

        System.out.println("\n=== K12: formatTimestamp extreme epoch values ===");
        for (long v : new long[]{0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE}) {
            try {
                System.out.println("  epoch=" + v + " -> " + Formatters.INSTANCE.formatTimestamp(v));
            } catch (Throwable t) {
                System.out.println("  epoch=" + v + " -> THREW " + t.getClass().getName() + ": " + t.getMessage());
            }
        }
    }
}
