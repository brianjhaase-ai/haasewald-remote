import com.haasewald.remote.core.*;
import java.io.*;
import java.util.*;

/** Runs the app's core on a desktop: one JSON request per line in, one reply per line out. */
public class Harness {
    public static void main(String[] a) throws Exception {
        final PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, "UTF-8");
        final File f = new File(a[1]);
        Hub hub = new Hub(new Hub.Store() {
            public String load() { try { return f.exists() ? new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8") : ""; } catch (IOException e) { throw new RuntimeException(e); } }
            public void save(String j) { try { java.nio.file.Files.write(f.toPath(), j.getBytes("UTF-8")); } catch (IOException e) { throw new RuntimeException(e); } }
        }, () -> a.length > 2 ? a[2] : "", new String(java.nio.file.Files.readAllBytes(new File(a[0]).toPath()), "UTF-8"));
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        for (String l; (l = in.readLine()) != null; ) {
            Map<String, Object> m = Json.obj(Json.parse(l));
            final Object id = m.get("n");
            if ("release".equals(m.get("method"))) {
                String r;
                try { Release x = Release.parse(Json.str(m.get("json")), "me/app"); r = "{\"ok\":true,\"value\":" + x.build + "}"; }
                catch (RemoteException e) { r = "{\"ok\":false}"; }
                out.println("{\"n\":" + id + ",\"r\":" + r + "}");
            } else hub.call(Json.str(m.get("method")), Json.write(m.get("args")), r -> { synchronized (out) { out.println("{\"n\":" + id + ",\"r\":" + r + "}"); } });
        }
    }
}
