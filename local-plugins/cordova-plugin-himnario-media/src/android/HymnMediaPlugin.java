package com.daniel.himnario.media;

import android.Manifest;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import org.apache.cordova.CallbackContext;
import org.apache.cordova.CordovaPlugin;
import org.apache.cordova.PluginResult;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class HymnMediaPlugin extends CordovaPlugin implements HymnMediaService.ServiceEventListener {

    private static final int REQ_POST_NOTIFICATIONS = 9021;
    private CallbackContext eventCallbackContext;

    @Override
    protected void pluginInitialize() {
        super.pluginInitialize();
        HymnMediaService.setEventListener(this);
    }

    @Override
    public void onDestroy() {
        HymnMediaService.setEventListener(null);
        super.onDestroy();
    }

    @Override
    public boolean execute(String action, JSONArray args, CallbackContext callbackContext) throws JSONException {
        if ("registerListener".equals(action)) {
            this.eventCallbackContext = callbackContext;
            HymnMediaService.setEventListener(this);
            PluginResult result = new PluginResult(PluginResult.Status.NO_RESULT);
            result.setKeepCallback(true);
            callbackContext.sendPluginResult(result);
            return true;
        }

        if ("playTrack".equals(action)) {
            JSONObject opts = args.optJSONObject(0);
            if (opts == null) opts = new JSONObject();
            requestNotificationPermissionIfNeeded();

            Intent intent = new Intent(cordova.getActivity(), HymnMediaService.class);
            intent.setAction(HymnMediaService.ACTION_PLAY_URL);
            intent.putExtra("url", opts.optString("url", ""));
            intent.putExtra("title", opts.optString("title", "Himnario Adventista"));
            intent.putExtra("artist", opts.optString("artist", "Movimiento de Reforma"));
            intent.putExtra("album", opts.optString("album", ""));
            intent.putExtra("coverUrl", opts.optString("coverUrl", ""));
            intent.putExtra("hasPrev", opts.optBoolean("hasPrev", false));
            intent.putExtra("hasNext", opts.optBoolean("hasNext", false));

            startMediaService(intent);
            callbackContext.success();
            return true;
        }

        if ("pause".equals(action)) {
            sendServiceAction(HymnMediaService.ACTION_PAUSE);
            callbackContext.success();
            return true;
        }

        if ("resume".equals(action)) {
            sendServiceAction(HymnMediaService.ACTION_RESUME);
            callbackContext.success();
            return true;
        }

        if ("stop".equals(action)) {
            sendServiceAction(HymnMediaService.ACTION_STOP);
            callbackContext.success();
            return true;
        }

        if ("seekTo".equals(action)) {
            JSONObject opts = args.optJSONObject(0);
            double posSec = opts != null ? opts.optDouble("positionSec", 0) : 0;
            Intent intent = new Intent(cordova.getActivity(), HymnMediaService.class);
            intent.setAction(HymnMediaService.ACTION_SEEK_TO);
            intent.putExtra("positionMs", (long) (posSec * 1000L));
            startMediaService(intent);
            callbackContext.success();
            return true;
        }

        if ("downloadFile".equals(action)) {
            JSONObject opts = args.optJSONObject(0);
            String url = opts != null ? opts.optString("url", "") : "";
            String filename = opts != null ? opts.optString("filename", "audio.mp3") : "audio.mp3";
            String title = opts != null ? opts.optString("title", filename) : filename;
            if (url.isEmpty()) {
                callbackContext.error("URL de descarga vacía");
                return true;
            }
            downloadWithManager(url, filename, title, callbackContext);
            return true;
        }

        return false;
    }

    private void startMediaService(Intent intent) {
        Context ctx = cordova.getActivity().getApplicationContext();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(intent);
        } else {
            ctx.startService(intent);
        }
    }

    private void sendServiceAction(String action) {
        Context ctx = cordova.getActivity().getApplicationContext();
        Intent intent = new Intent(ctx, HymnMediaService.class);
        intent.setAction(action);
        ctx.startService(intent);
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (!cordova.hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
                cordova.requestPermission(this, REQ_POST_NOTIFICATIONS, Manifest.permission.POST_NOTIFICATIONS);
            }
        }
    }

    @Override
    public void onRequestPermissionResult(int requestCode, String[] permissions, int[] grantResults) throws JSONException {
        if (requestCode == REQ_POST_NOTIFICATIONS && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            sendServiceAction(HymnMediaService.ACTION_REFRESH_NOTIFICATION);
        }
    }

    private void downloadWithManager(String url, String filename, String title, CallbackContext callbackContext) {
        try {
            String safeName = filename.replaceAll("[\\\\/?%*:|\"<>]", "_").trim();
            if (!safeName.toLowerCase().endsWith(".mp3")) {
                safeName += ".mp3";
            }

            Context ctx = cordova.getActivity().getApplicationContext();
            DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) {
                callbackContext.error("DownloadManager no disponible");
                return;
            }

            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setTitle(title);
            req.setDescription("Descargando audio - HimnarioMR");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeName);
            req.allowScanningByMediaScanner();

            long id = dm.enqueue(req);
            JSONObject res = new JSONObject();
            res.put("downloadId", id);
            res.put("filename", safeName);
            callbackContext.success(res);
        } catch (Exception e) {
            callbackContext.error("Error al descargar: " + e.getMessage());
        }
    }

    @Override
    public void onServiceEvent(JSONObject event) {
        if (eventCallbackContext != null) {
            PluginResult result = new PluginResult(PluginResult.Status.OK, event);
            result.setKeepCallback(true);
            eventCallbackContext.sendPluginResult(result);
        }
    }
}
