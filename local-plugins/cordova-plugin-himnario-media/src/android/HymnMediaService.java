package com.daniel.himnario.media;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class HymnMediaService extends Service implements
        MediaPlayer.OnPreparedListener,
        MediaPlayer.OnCompletionListener,
        MediaPlayer.OnErrorListener,
        AudioManager.OnAudioFocusChangeListener {

    public interface ServiceEventListener {
        void onServiceEvent(JSONObject event);
    }

    public static final String ACTION_PLAY_URL = "com.daniel.himnario.media.PLAY_URL";
    public static final String ACTION_PAUSE = "com.daniel.himnario.media.PAUSE";
    public static final String ACTION_RESUME = "com.daniel.himnario.media.RESUME";
    public static final String ACTION_TOGGLE = "com.daniel.himnario.media.TOGGLE";
    public static final String ACTION_NEXT = "com.daniel.himnario.media.NEXT";
    public static final String ACTION_PREV = "com.daniel.himnario.media.PREV";
    public static final String ACTION_STOP = "com.daniel.himnario.media.STOP";
    public static final String ACTION_SEEK_TO = "com.daniel.himnario.media.SEEK_TO";
    public static final String ACTION_REFRESH_NOTIFICATION = "com.daniel.himnario.media.REFRESH";

    private static final String CHANNEL_ID = "himnario_media_channel";
    private static final int NOTIFICATION_ID = 7741;

    private static volatile ServiceEventListener eventListener;

    public static void setEventListener(ServiceEventListener listener) {
        eventListener = listener;
    }

    private MediaPlayer mediaPlayer;
    private MediaSession mediaSession;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private PowerManager.WakeLock wakeLock;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private String currentUrl = "";
    private String currentTitle = "Himnario Adventista";
    private String currentArtist = "Movimiento de Reforma";
    private String currentAlbum = "";
    private String currentCoverUrl = "";
    private Bitmap currentCoverBitmap = null;
    private boolean hasPrev = false;
    private boolean hasNext = false;
    private boolean isPrepared = false;
    private boolean isPaused = false;
    private boolean playWhenPrepared = true;
    private boolean noisyRegistered = false;

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                pausePlayback();
            }
        }
    };

    private final Runnable progressRunnable = new Runnable() {
        @Override
        public void run() {
            if (mediaPlayer != null && isPrepared && mediaPlayer.isPlaying()) {
                emitState("playing");
                handler.postDelayed(this, 500);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HimnarioMR::MediaWakeLock");
        }

        createNotificationChannel();
        initMediaSession();
    }

    private void initMediaSession() {
        mediaSession = new MediaSession(this, "HimnarioMediaSession");
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                resumePlayback();
                emitAction("play");
            }

            @Override
            public void onPause() {
                pausePlayback();
                emitAction("pause");
            }

            @Override
            public void onSkipToNext() {
                emitAction("next");
            }

            @Override
            public void onSkipToPrevious() {
                emitAction("prev");
            }

            @Override
            public void onStop() {
                stopPlaybackAndService(true);
            }

            @Override
            public void onSeekTo(long pos) {
                seekPlayback(pos);
            }
        });
        mediaSession.setActive(true);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Reproducción de Audio",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Controles de reproducción en segundo plano de HimnarioMR");
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            channel.setShowBadge(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || intent.getAction() == null) {
            return START_NOT_STICKY;
        }

        String action = intent.getAction();
        switch (action) {
            case ACTION_PLAY_URL:
                currentUrl = intent.getStringExtra("url");
                currentTitle = safeStr(intent.getStringExtra("title"), "Himnario Adventista");
                currentArtist = safeStr(intent.getStringExtra("artist"), "Movimiento de Reforma");
                currentAlbum = safeStr(intent.getStringExtra("album"), "");
                String newCover = safeStr(intent.getStringExtra("coverUrl"), "");
                hasPrev = intent.getBooleanExtra("hasPrev", false);
                hasNext = intent.getBooleanExtra("hasNext", false);

                if (!newCover.equals(currentCoverUrl)) {
                    currentCoverUrl = newCover;
                    currentCoverBitmap = null;
                    if (!currentCoverUrl.isEmpty()) {
                        loadCoverAsync(currentCoverUrl);
                    }
                }

                startForeground(NOTIFICATION_ID, buildNotification(true, true));
                playNewUrl(currentUrl);
                break;

            case ACTION_PAUSE:
                pausePlayback();
                break;

            case ACTION_RESUME:
                resumePlayback();
                break;

            case ACTION_TOGGLE:
                if (mediaPlayer != null && isPrepared && mediaPlayer.isPlaying()) {
                    pausePlayback();
                    emitAction("pause");
                } else {
                    resumePlayback();
                    emitAction("play");
                }
                break;

            case ACTION_NEXT:
                emitAction("next");
                break;

            case ACTION_PREV:
                emitAction("prev");
                break;

            case ACTION_STOP:
                stopPlaybackAndService(true);
                break;

            case ACTION_SEEK_TO:
                long posMs = intent.getLongExtra("positionMs", 0L);
                seekPlayback(posMs);
                break;

            case ACTION_REFRESH_NOTIFICATION:
                updateNotification();
                break;
        }

        return START_NOT_STICKY;
    }

    private String safeStr(String val, String fallback) {
        return (val != null && !val.trim().isEmpty()) ? val : fallback;
    }

    private void playNewUrl(String url) {
        handler.removeCallbacks(progressRunnable);
        isPrepared = false;
        isPaused = false;
        playWhenPrepared = true;

        if (url == null || url.trim().isEmpty()) {
            emitError("URL de audio vacía");
            return;
        }

        if (!requestAudioFocus()) {
            emitError("No se pudo obtener foco de audio");
            return;
        }

        acquireWakeLock();
        registerNoisyReceiver();

        try {
            if (mediaPlayer == null) {
                mediaPlayer = new MediaPlayer();
            } else {
                mediaPlayer.reset();
            }

            mediaPlayer.setAudioAttributes(
                    new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
            );
            mediaPlayer.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            mediaPlayer.setOnPreparedListener(this);
            mediaPlayer.setOnCompletionListener(this);
            mediaPlayer.setOnErrorListener(this);
            mediaPlayer.setDataSource(url);
            mediaPlayer.prepareAsync();

            updateMediaSession(PlaybackState.STATE_BUFFERING, 0);
            updateNotification();
            emitState("loading");
        } catch (Exception e) {
            emitError("No se pudo cargar el audio: " + e.getMessage());
        }
    }

    @Override
    public void onPrepared(MediaPlayer mp) {
        isPrepared = true;
        if (!playWhenPrepared) {
            isPaused = true;
            updateMediaSession(PlaybackState.STATE_PAUSED, 0);
            updateNotification();
            emitState("paused");
            releaseWakeLock();
            return;
        }
        isPaused = false;
        mp.start();
        updateMediaSession(PlaybackState.STATE_PLAYING, mp.getCurrentPosition());
        updateNotification();
        emitState("playing");
        handler.removeCallbacks(progressRunnable);
        handler.postDelayed(progressRunnable, 400);
    }

    @Override
    public void onCompletion(MediaPlayer mp) {
        handler.removeCallbacks(progressRunnable);
        isPaused = true;
        updateMediaSession(PlaybackState.STATE_PAUSED, mp.getDuration());
        updateNotification();
        emitState("ended");
    }

    @Override
    public boolean onError(MediaPlayer mp, int what, int extra) {
        handler.removeCallbacks(progressRunnable);
        isPrepared = false;
        updateMediaSession(PlaybackState.STATE_ERROR, 0);
        updateNotification();
        emitError("Error de reproducción (" + what + "/" + extra + ")");
        return true;
    }

    private void pausePlayback() {
        handler.removeCallbacks(progressRunnable);
        playWhenPrepared = false;
        if (mediaPlayer != null && isPrepared && mediaPlayer.isPlaying()) {
            mediaPlayer.pause();
            isPaused = true;
            updateMediaSession(PlaybackState.STATE_PAUSED, mediaPlayer.getCurrentPosition());
            updateNotification();
            emitState("paused");
        } else if (mediaPlayer != null && !isPrepared) {
            isPaused = true;
            updateMediaSession(PlaybackState.STATE_PAUSED, 0);
            updateNotification();
            emitState("paused");
        }
        releaseWakeLock();
    }

    private void resumePlayback() {
        playWhenPrepared = true;
        if (mediaPlayer != null && isPrepared && !mediaPlayer.isPlaying()) {
            if (requestAudioFocus()) {
                acquireWakeLock();
                mediaPlayer.start();
                isPaused = false;
                updateMediaSession(PlaybackState.STATE_PLAYING, mediaPlayer.getCurrentPosition());
                updateNotification();
                emitState("playing");
                handler.removeCallbacks(progressRunnable);
                handler.postDelayed(progressRunnable, 400);
            }
        }
    }

    private void seekPlayback(long positionMs) {
        if (mediaPlayer != null && isPrepared) {
            int safePos = (int) Math.max(0, Math.min(positionMs, mediaPlayer.getDuration()));
            mediaPlayer.seekTo(safePos);
            int state = mediaPlayer.isPlaying() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
            updateMediaSession(state, safePos);
            emitState(mediaPlayer.isPlaying() ? "playing" : "paused");
        }
    }

    private void stopPlaybackAndService(boolean notifyJs) {
        handler.removeCallbacks(progressRunnable);
        isPrepared = false;
        isPaused = false;

        if (mediaPlayer != null) {
            try {
                if (mediaPlayer.isPlaying()) mediaPlayer.stop();
                mediaPlayer.reset();
                mediaPlayer.release();
            } catch (Exception ignored) {}
            mediaPlayer = null;
        }

        unregisterNoisyReceiver();
        abandonAudioFocus();
        releaseWakeLock();

        if (mediaSession != null) {
            updateMediaSession(PlaybackState.STATE_STOPPED, 0);
        }

        if (notifyJs) {
            emitState("stopped");
            emitAction("stop");
        }

        stopForeground(true);
        stopSelf();
    }

    private boolean requestAudioFocus() {
        if (audioManager == null) return true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(this)
                    .build();
            return audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        } else {
            return audioManager.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                    == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        }
    }

    private void abandonAudioFocus() {
        if (audioManager == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
            audioManager.abandonAudioFocusRequest(focusRequest);
        } else {
            audioManager.abandonAudioFocus(this);
        }
    }

    @Override
    public void onAudioFocusChange(int focusChange) {
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            pausePlayback();
        } else if (focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            if (mediaPlayer != null && isPrepared) {
                mediaPlayer.setVolume(0.25f, 0.25f);
            }
        } else if (focusChange == AudioManager.AUDIOFOCUS_GAIN) {
            if (mediaPlayer != null && isPrepared) {
                mediaPlayer.setVolume(1.0f, 1.0f);
                if (isPaused) resumePlayback();
            }
        }
    }

    private void acquireWakeLock() {
        if (wakeLock != null && !wakeLock.isHeld()) {
            wakeLock.acquire(60 * 60 * 1000L);
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Exception ignored) {}
        }
    }

    private void registerNoisyReceiver() {
        if (!noisyRegistered) {
            registerReceiver(noisyReceiver, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
            noisyRegistered = true;
        }
    }

    private void unregisterNoisyReceiver() {
        if (noisyRegistered) {
            try {
                unregisterReceiver(noisyReceiver);
            } catch (Exception ignored) {}
            noisyRegistered = false;
        }
    }

    private void loadCoverAsync(final String coverUrl) {
        executor.execute(() -> {
            try {
                URL url = new URL(coverUrl);
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                conn.setDoInput(true);
                conn.connect();
                if (conn.getResponseCode() == HttpURLConnection.HTTP_OK) {
                    InputStream is = conn.getInputStream();
                    Bitmap bmp = BitmapFactory.decodeStream(is);
                    is.close();
                    if (bmp != null && coverUrl.equals(currentCoverUrl)) {
                        currentCoverBitmap = bmp;
                        handler.post(() -> {
                            int state = (mediaPlayer != null && isPrepared && mediaPlayer.isPlaying())
                                    ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
                            long pos = (mediaPlayer != null && isPrepared) ? mediaPlayer.getCurrentPosition() : 0;
                            updateMediaSession(state, pos);
                            updateNotification();
                        });
                    }
                }
            } catch (Exception ignored) {}
        });
    }

    private void updateMediaSession(int stateCode, long positionMs) {
        if (mediaSession == null) return;
        long durationMs = (mediaPlayer != null && isPrepared) ? Math.max(0, mediaPlayer.getDuration()) : 0;

        MediaMetadata.Builder meta = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, currentArtist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, currentAlbum)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs);

        if (currentCoverBitmap != null) {
            meta.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, currentCoverBitmap);
        }
        mediaSession.setMetadata(meta.build());

        long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_STOP
                | PlaybackState.ACTION_SEEK_TO;
        if (hasPrev) actions |= PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        if (hasNext) actions |= PlaybackState.ACTION_SKIP_TO_NEXT;

        PlaybackState state = new PlaybackState.Builder()
                .setActions(actions)
                .setState(stateCode, positionMs, stateCode == PlaybackState.STATE_PLAYING ? 1.0f : 0.0f)
                .build();
        mediaSession.setPlaybackState(state);
    }

    private void updateNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            boolean isPlaying = mediaPlayer != null && isPrepared && mediaPlayer.isPlaying();
            nm.notify(NOTIFICATION_ID, buildNotification(isPlaying, !isPrepared));
        }
    }

    private PendingIntent makeServicePendingIntent(String action, int reqCode) {
        Intent intent = new Intent(this, HymnMediaService.class);
        intent.setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getService(this, reqCode, intent, flags);
    }

    private Notification buildNotification(boolean isPlaying, boolean isLoading) {
        Intent launchIntent = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launchIntent == null) launchIntent = new Intent();
        launchIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int contentFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            contentFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent contentIntent = PendingIntent.getActivity(this, 100, launchIntent, contentFlags);

        Notification.Builder builder = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        int smallIcon = getApplicationInfo().icon != 0 ? getApplicationInfo().icon : android.R.drawable.ic_media_play;
        Bitmap largeIcon = currentCoverBitmap != null
                ? currentCoverBitmap
                : BitmapFactory.decodeResource(getResources(), smallIcon);

        String subText = isLoading ? "Cargando audio..." : currentAlbum;

        builder.setSmallIcon(smallIcon)
                .setLargeIcon(largeIcon)
                .setContentTitle(currentTitle)
                .setContentText(currentArtist)
                .setSubText(subText)
                .setContentIntent(contentIntent)
                .setDeleteIntent(makeServicePendingIntent(ACTION_STOP, 105))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(isPlaying || isLoading)
                .setShowWhen(false);

        List<Integer> compactIndices = new ArrayList<>();
        int actionIndex = 0;

        if (hasPrev) {
            builder.addAction(new Notification.Action.Builder(
                    android.R.drawable.ic_media_previous,
                    "Anterior",
                    makeServicePendingIntent(ACTION_PREV, 101)
            ).build());
            compactIndices.add(actionIndex++);
        }

        int playPauseIcon = isPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play;
        String playPauseLabel = isPlaying ? "Pausar" : "Reproducir";
        builder.addAction(new Notification.Action.Builder(
                playPauseIcon,
                playPauseLabel,
                makeServicePendingIntent(ACTION_TOGGLE, 102)
        ).build());
        compactIndices.add(actionIndex++);

        if (hasNext) {
            builder.addAction(new Notification.Action.Builder(
                    android.R.drawable.ic_media_next,
                    "Siguiente",
                    makeServicePendingIntent(ACTION_NEXT, 103)
            ).build());
            compactIndices.add(actionIndex++);
        }

        builder.addAction(new Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Detener",
                makeServicePendingIntent(ACTION_STOP, 104)
        ).build());
        if (compactIndices.size() < 3) {
            compactIndices.add(actionIndex);
        }

        int[] compactArray = new int[Math.min(3, compactIndices.size())];
        for (int i = 0; i < compactArray.length; i++) {
            compactArray[i] = compactIndices.get(i);
        }

        Notification.MediaStyle mediaStyle = new Notification.MediaStyle()
                .setMediaSession(mediaSession.getSessionToken())
                .setShowActionsInCompactView(compactArray);
        builder.setStyle(mediaStyle);

        return builder.build();
    }

    private void emitState(String status) {
        if (eventListener == null) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "state");
            obj.put("status", status);
            boolean playing = mediaPlayer != null && isPrepared && mediaPlayer.isPlaying();
            double currentSec = (mediaPlayer != null && isPrepared) ? (mediaPlayer.getCurrentPosition() / 1000.0) : 0;
            double durationSec = (mediaPlayer != null && isPrepared) ? (Math.max(0, mediaPlayer.getDuration()) / 1000.0) : 0;
            obj.put("isPlaying", playing);
            obj.put("currentTime", currentSec);
            obj.put("duration", durationSec);
            eventListener.onServiceEvent(obj);
        } catch (Exception ignored) {}
    }

    private void emitError(String message) {
        if (eventListener == null) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "state");
            obj.put("status", "error");
            obj.put("isPlaying", false);
            obj.put("error", message);
            eventListener.onServiceEvent(obj);
        } catch (Exception ignored) {}
    }

    private void emitAction(String actionName) {
        if (eventListener == null) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "action");
            obj.put("action", actionName);
            eventListener.onServiceEvent(obj);
        } catch (Exception ignored) {}
    }

    @Override
    public void onDestroy() {
        stopPlaybackAndService(false);
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
        executor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
