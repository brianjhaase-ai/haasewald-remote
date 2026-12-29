package com.haasewald.remote.core;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The newest published version. The build number is also the app's versionCode. */
public final class Release {
    public final int build;
    public final String version, url;
    public final long size;
    private Release(int build, String version, String url, long size) { this.build = build; this.version = version; this.url = url; this.size = size; }

    private static final Pattern TAG = Pattern.compile("v(.+)-build(\\d+)");

    /** Reads GitHub's "latest release" answer. Only accepts files from the app's own repository. */
    public static Release parse(String json, String repo) throws RemoteException {
        Map<String, Object> r;
        try { r = Json.obj(Json.parse(json)); } catch (RuntimeException e) { throw new RemoteException("The update server sent something unexpected."); }
        Matcher m = TAG.matcher(Json.str(r.get("tag_name")));
        if (!m.matches()) throw new RemoteException("Couldn’t read the newest version’s number.");
        for (Object o : Json.arr(r.get("assets"))) {
            Map<String, Object> a = Json.obj(o);
            String url = Json.str(a.get("browser_download_url"));
            if (url.endsWith(".apk") && url.startsWith("https://github.com/" + repo + "/releases/download/"))
                return new Release(Integer.parseInt(m.group(2)), m.group(1), url, a.get("size") instanceof Number ? ((Number) a.get("size")).longValue() : -1);
        }
        throw new RemoteException("The newest version has no app file yet.");
    }
}
