package de.lehner.mindtank;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.UUID;

/** Nimmt Ideen aus dem Assistenten entgegen, auch wenn Mind Tank gerade nicht offen ist. Nur der Assistent darf hinein. */
public class Eingang extends ContentProvider {
  private static final String ABSENDER = "de.lehner.assistent";
  static final String BILDNAME = "[a-zA-Z0-9-]{8,60}\\.jpg";

  static File ordner(Context c, String name) { File d = new File(c.getFilesDir(), name); d.mkdirs(); return d; }
  static File bilder(Context c) { return ordner(c, "bilder"); }
  static String lies(File f) throws java.io.IOException { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }
  /** Erst fertig schreiben, dann umbenennen: nie eine halbe Datei. */
  static void schreib(File ziel, String text) throws java.io.IOException {
    File t = new File(ziel.getPath() + ".neu");
    try (FileOutputStream o = new FileOutputStream(t)) { o.write(text.getBytes(StandardCharsets.UTF_8)); o.getFD().sync(); }
    if (!t.renameTo(ziel)) throw new java.io.IOException("umbenennen");
  }

  private void pruefen() { if (!ABSENDER.equals(getCallingPackage())) throw new SecurityException("Nur der Assistent"); }

  @Override public boolean onCreate() { return true; }

  @Override public Bundle call(String was, String wert, Bundle extras) {
    pruefen();
    Bundle b = new Bundle();
    try {
      if ("tanks".equals(was)) {
        File f = new File(getContext().getFilesDir(), "tanks.json");
        b.putString("tanks", f.exists() ? lies(f) : "[]");
        File o = new File(getContext().getFilesDir(), "offen.json");
        b.putString("offen", o.exists() ? lies(o) : "[]");
        b.putString("wartend", wartend(getContext()));
      } else if ("idee".equals(was) && wert != null) {
        new JSONObject(wert); // muss lesbar sein
        schreib(new File(ordner(getContext(), "eingang"), System.currentTimeMillis() + "-" + UUID.randomUUID() + ".json"), wert);
        b.putBoolean("ok", true);
        MainActivity.neuerEingang();
      }
    } catch (Exception e) { b.putBoolean("ok", false); }
    return b;
  }

  /** Bilder schickt der Assistent vor der Idee: content://de.lehner.mindtank.eingang/bild/NAME.jpg */
  @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    pruefen();
    String n = uri.getLastPathSegment();
    if (n == null || !n.matches(BILDNAME)) throw new FileNotFoundException();
    return ParcelFileDescriptor.open(new File(bilder(getContext()), n), ParcelFileDescriptor.parseMode("w".equals(mode) ? "wt" : mode));
  }

  static String wartend(Context c) {
    JSONArray a = new JSONArray();
    File[] l = ordner(c, "eingang").listFiles((d, n) -> n.endsWith(".json"));
    if (l == null) return "[]";
    Arrays.sort(l);
    for (File f : l) try { JSONObject o = new JSONObject(lies(f)); o.put("datei", f.getName()); a.put(o); } catch (Exception ignored) { }
    return a.toString();
  }

  @Override public String getType(Uri u) { return "image/jpeg"; }
  @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
  @Override public Uri insert(Uri u, ContentValues v) { return null; }
  @Override public int delete(Uri u, String s, String[] a) { return 0; }
  @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
