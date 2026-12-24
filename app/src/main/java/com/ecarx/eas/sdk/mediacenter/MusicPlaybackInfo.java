package com.ecarx.eas.sdk.mediacenter;

import android.app.PendingIntent;
import android.net.Uri;

/* loaded from: classes4.dex */
public class MusicPlaybackInfo {
    private Uri Lyric;
    private String album;
    private String appIcon;
    private String appName;
    private String artist;
    private Uri artwork;
    private boolean collected;
    private String currentLyricSentence;
    private int displayId;
    private boolean downloaded;
    private long duration;
    private PendingIntent launchIntent;
    private int loopMode;
    private String lyricContent;
    private Uri mediaPath;
    private String mediaType;
    private Uri nextArtwork;
    private String packageName;
    private int playbackStatus;
    private PendingIntent playerIntent;
    private int playingItemPositionInQueue;
    private String playingMediaListId;
    private int playingMediaListType;
    private Uri previousArtwork;
    private String radioFrequency;
    private int radioMode;
    private String radioStationName;
    private int sourceType;
    private boolean supportCollect;
    private boolean supportDownload;
    private boolean supportLoopModeSwitch;
    private boolean supportVrCtrlPlayStatus;
    private String title;
    private String uuid;
    private int vip;

    public String getAlbum() {
        return this.album;
    }

    public String getAppIcon() {
        return this.appIcon;
    }

    public String getAppName() {
        return this.appName;
    }

    public String getArtist() {
        return this.artist;
    }

    public Uri getArtwork() {
        return this.artwork;
    }

    public String getCurrentLyricSentence() {
        return this.currentLyricSentence;
    }

    public int getDisplayId() {
        return this.displayId;
    }

    public long getDuration() {
        return this.duration;
    }

    public PendingIntent getLaunchIntent() {
        return this.launchIntent;
    }

    public int getLoopMode() {
        return this.loopMode;
    }

    public Uri getLyric() {
        return this.Lyric;
    }

    public String getLyricContent() {
        return this.lyricContent;
    }

    public Uri getMediaPath() {
        return this.mediaPath;
    }

    public String getMediaType() {
        return this.mediaType;
    }

    public Uri getNextArtwork() {
        return this.nextArtwork;
    }

    public String getPackageName() {
        return this.packageName;
    }

    public int getPlaybackStatus() {
        return this.playbackStatus;
    }

    public PendingIntent getPlayerIntent() {
        return this.playerIntent;
    }

    public int getPlayingItemPositionInQueue() {
        return this.playingItemPositionInQueue;
    }

    public String getPlayingMediaListId() {
        return this.playingMediaListId;
    }

    public int getPlayingMediaListType() {
        return this.playingMediaListType;
    }

    public Uri getPreviousArtwork() {
        return this.previousArtwork;
    }

    public String getRadioFrequency() {
        return this.radioFrequency;
    }

    public int getRadioMode() {
        return this.radioMode;
    }

    public String getRadioStationName() {
        return this.radioStationName;
    }

    public int getSourceType() {
        return this.sourceType;
    }

    public String getTitle() {
        return this.title;
    }

    public String getUuid() {
        return this.uuid;
    }

    public int getVip() {
        return this.vip;
    }

    public boolean isCollected() {
        return this.collected;
    }

    public boolean isDownloaded() {
        return this.downloaded;
    }

    public boolean isSupportCollect() {
        return this.supportCollect;
    }

    public boolean isSupportDownload() {
        return this.supportDownload;
    }

    public boolean isSupportLoopModeSwitch() {
        return this.supportLoopModeSwitch;
    }

    public boolean isSupportVrCtrlPlayStatus() {
        return this.supportVrCtrlPlayStatus;
    }

    public void setDuration(long j) {
        this.duration = j;
    }

}
