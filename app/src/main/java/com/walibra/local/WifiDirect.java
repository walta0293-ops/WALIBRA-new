package com.walibra.local;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.wifi.WpsInfo;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Looper;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Wi-Fi Direct (WifiP2pManager) wrapper for WALIBRA's two-phone link.
 *
 * <p>This class only forms the P2P group; it does not move app data. Once
 * {@link Listener#onGroupFormed(GroupState)} fires, the existing socket code
 * takes over unchanged:
 * <ul>
 *   <li>Group owner ({@code state.isGroupOwner}): listen with
 *       {@code new ServerSocket(PORT)} and accept.</li>
 *   <li>Group client: connect a {@code Socket} to
 *       {@code state.clientConnectHost()} (the group owner's address) on the
 *       same PORT.</li>
 * </ul>
 * Socket direction is decided by group ownership, not by the WALIBRA
 * sender/receiver role, so pairing-code logic stays as it is. The simplest
 * deterministic setup is: sender calls {@link #createGroup()} (becomes owner
 * and keeps listening as today), receiver calls {@link #startDiscovery()},
 * then {@link #connect(Peer, int)} on the sender's peer entry (becomes
 * client and dials {@code groupOwnerAddress}, typically 192.168.49.1).
 *
 * <p>All operations are asynchronous: a {@code true} return means the request
 * was submitted, not that it finished. Results arrive through {@link Listener}
 * on the main thread (the channel is initialized with the main looper and the
 * broadcast receiver is registered without a handler). Nothing here blocks,
 * spawns threads, or holds an Activity: only the application context is kept.
 *
 * <p>Lifecycle: create once, {@link #start()} in onResume, {@link #stop()} in
 * onPause, {@link #disconnect()} to leave the group, {@link #close()} when the
 * owner is destroyed for good. start/stop/close are idempotent and safe to
 * call in any order.
 *
 * <p>Permissions: API 33+ needs NEARBY_WIFI_DEVICES (declared with
 * neverForLocation); API 26–32 needs ACCESS_FINE_LOCATION (and the system
 * Location toggle on, or discovery silently finds nothing). The caller must
 * request {@link #requiredPermission()} at runtime; every operation here
 * re-checks it and reports an Arabic error instead of crashing.
 */
public final class WifiDirect {

    /** This device's role inside the P2P group. */
    public enum GroupRole { NONE, OWNER, CLIENT }

    /**
     * Events, always delivered on the main thread. All methods have empty
     * defaults; override only what the UI needs. onGroupFormed/onGroupLost
     * fire only on actual transitions (formed/owner/address change), so the
     * socket layer is never told to restart twice for the same group.
     */
    public interface Listener {
        /** Peer list changed (deduplicated, connected/available first). */
        default void onPeersChanged(List<Peer> peers) { }
        /** Group is up: start listening (owner) or dial clientConnectHost(). */
        default void onGroupFormed(GroupState state) { }
        /** Group went away (disconnect, peer left, Wi-Fi turned off). */
        default void onGroupLost() { }
        /** Wi-Fi P2P itself was enabled/disabled (Wi-Fi toggle). */
        default void onP2pStateChanged(boolean enabled) { }
        /** Peer discovery started/stopped. */
        default void onDiscoveryChanged(boolean discovering) { }
        /** This device's own name/address as other phones see it. */
        default void onThisDeviceChanged(String name, String address) { }
        /** Progress note in Arabic, safe to show as status text. */
        default void onInfo(String arabicMessage) { }
        /** Failure in Arabic, safe to show as status text/toast. */
        default void onError(String arabicMessage) { }
    }

    /** One discovered peer. Pure value object (no Android types). */
    public static final class Peer {
        public final String name;     // may be empty; see displayName()
        public final String address;  // MAC address, the connect() key
        public final int status;      // WifiP2pDevice status constant

        public Peer(String name, String address, int status) {
            this.name = name == null ? "" : name.trim();
            this.address = address == null ? "" : address.trim();
            this.status = status;
        }

        public String displayName() {
            return name.isEmpty() ? "جهاز بدون اسم" : name;
        }

        public boolean isConnected() { return status == WifiP2pDevice.CONNECTED; }
        public boolean isAvailable() { return status == WifiP2pDevice.AVAILABLE; }
        public String statusAr() { return deviceStatusAr(status); }

        @Override public boolean equals(Object o) {
            if (!(o instanceof Peer)) return false;
            Peer p = (Peer) o;
            return status == p.status && name.equals(p.name)
                    && address.equalsIgnoreCase(p.address);
        }

        @Override public int hashCode() {
            return Objects.hash(name, address.toLowerCase(Locale.US), status);
        }

        @Override public String toString() {
            return displayName() + " (" + address + ", " + statusAr() + ")";
        }
    }

    /**
     * Snapshot of the P2P group. Pure value object: buildable and testable
     * without Android. When no group is formed, owner/address are normalized
     * away so a stale address can never be dialed.
     */
    public static final class GroupState {
        public final boolean groupFormed;
        public final boolean isGroupOwner;
        /** Owner's IP; null when no group, or briefly while it settles. */
        public final InetAddress groupOwnerAddress;
        /** groupOwnerAddress as text; null under the same conditions. */
        public final String groupOwnerHost;

        private GroupState(boolean formed, boolean owner, InetAddress address) {
            this.groupFormed = formed;
            this.isGroupOwner = formed && owner;
            this.groupOwnerAddress = formed ? address : null;
            this.groupOwnerHost = (formed && address != null)
                    ? address.getHostAddress() : null;
        }

        public static GroupState none() {
            return new GroupState(false, false, null);
        }

        public static GroupState of(boolean formed, boolean owner, InetAddress address) {
            return new GroupState(formed, owner, address);
        }

        /** Numeric-IP variant (no DNS lookup is ever performed). */
        public static GroupState of(boolean formed, boolean owner, String ownerHost) {
            InetAddress address = null;
            if (formed && isUsableIpv4(ownerHost)) {
                try {
                    address = InetAddress.getByName(ownerHost.trim());
                } catch (Exception ignored) {
                    address = null;
                }
            }
            return new GroupState(formed, owner, address);
        }

        public GroupRole role() {
            return roleOf(groupFormed, isGroupOwner);
        }

        /** True when this device should open the ServerSocket. */
        public boolean shouldListenForSocket() {
            return shouldListen(groupFormed, isGroupOwner);
        }

        /**
         * Host this device should dial, or null when it should listen
         * instead (owner), when there is no group, or when the owner
         * address has not settled yet (wait for the next onGroupFormed or
         * call requestConnectionInfo() again).
         */
        public String clientConnectHost() {
            return WifiDirect.clientConnectHost(groupFormed, isGroupOwner,
                    groupOwnerHost);
        }

        @Override public boolean equals(Object o) {
            if (!(o instanceof GroupState)) return false;
            GroupState g = (GroupState) o;
            return groupFormed == g.groupFormed && isGroupOwner == g.isGroupOwner
                    && Objects.equals(groupOwnerHost, g.groupOwnerHost);
        }

        @Override public int hashCode() {
            return Objects.hash(groupFormed, isGroupOwner, groupOwnerHost);
        }

        @Override public String toString() {
            if (!groupFormed) return "GroupState{none}";
            return "GroupState{" + (isGroupOwner ? "owner" : "client")
                    + ", ownerHost=" + groupOwnerHost + "}";
        }
    }

    // ------------------------------------------------------------------
    // Pure logic (no Android calls; unit-tested on the host JVM).
    // ------------------------------------------------------------------

    /** Runtime permission Wi-Fi Direct needs on the given API level. */
    public static String requiredPermissionForSdk(int sdkInt) {
        return sdkInt >= 33
                ? "android.permission.NEARBY_WIFI_DEVICES"
                : "android.permission.ACCESS_FINE_LOCATION";
    }

    /** Arabic explanation to show before asking for the permission. */
    public static String permissionRationaleAr(int sdkInt) {
        return sdkInt >= 33
                ? "يحتاج التطبيق إذن «الأجهزة القريبة عبر الواي فاي» ليجد الهاتف الآخر ويتصل به مباشرة دون إنترنت."
                : "يحتاج التطبيق إذن الموقع ليجد الهاتف الآخر عبر Wi-Fi Direct (شرط من نظام أندرويد في هذا الإصدار، ولا يُستخدم موقعك فعليًا). فعّل أيضًا زر «الموقع» في إعدادات الهاتف.";
    }

    /** Group-owner intent is 0 (prefer client) .. 15 (prefer owner). */
    public static int clampGroupOwnerIntent(int intent) {
        return Math.max(0, Math.min(15, intent));
    }

    /**
     * The only WPS setup this class will ever request: push-button.
     * PIN modes (KEYPAD, DISPLAY, LABEL) are weak and never used.
     */
    public static int secureWpsSetup() { return WpsInfo.PBC; }

    /** True only for WPS push-button; every PIN mode is rejected. */
    public static boolean isAcceptableWpsSetup(int setup) {
        return setup == WpsInfo.PBC;
    }

    /** True for WPS PIN modes, which must never be requested. */
    public static boolean isPinWpsSetup(int setup) {
        return setup == WpsInfo.KEYPAD || setup == WpsInfo.DISPLAY
                || setup == WpsInfo.LABEL;
    }

    /** WPA2 passphrase for a named group: 8-63 printable ASCII chars. */
    public static boolean isValidGroupPassphrase(String passphrase) {
        if (passphrase == null || passphrase.length() < 8
                || passphrase.length() > 63) {
            return false;
        }
        for (int i = 0; i < passphrase.length(); i++) {
            char c = passphrase.charAt(i);
            if (c < 0x20 || c > 0x7E) return false;
        }
        return true;
    }

    /**
     * Android requires P2P group names to start with "DIRECT-" and fit
     * in 32 characters. Builds one from a short suffix (for example the
     * pairing session id), stripping anything unsafe; returns null when
     * nothing usable remains.
     */
    public static String groupNetworkName(String suffix) {
        if (suffix == null) return null;
        String clean = suffix.replaceAll("[^A-Za-z0-9_-]", "");
        if (clean.isEmpty()) return null;
        String name = "DIRECT-WALIBRA-" + clean;
        return name.length() <= 32 ? name : name.substring(0, 32);
    }

    /** True when a group name is usable with the API 29+ builder. */
    public static boolean isValidGroupNetworkName(String name) {
        return name != null && name.startsWith("DIRECT-")
                && name.length() > 7 && name.length() <= 32;
    }

    /**
     * Cleanup decision, kept pure for tests: closing must remove the
     * group when one is formed or a connect/create is still pending, so
     * no group or half-open invitation is left behind.
     */
    public static boolean shouldRemoveGroupOnClose(boolean groupFormed,
                                                   boolean pendingConnectOrCreate) {
        return groupFormed || pendingConnectOrCreate;
    }

    public static GroupRole roleOf(boolean groupFormed, boolean isGroupOwner) {
        if (!groupFormed) return GroupRole.NONE;
        return isGroupOwner ? GroupRole.OWNER : GroupRole.CLIENT;
    }

    /** The group owner listens; the client dials. */
    public static boolean shouldListen(boolean groupFormed, boolean isGroupOwner) {
        return groupFormed && isGroupOwner;
    }

    /** Host to dial, or null when this device listens / has no usable host. */
    public static String clientConnectHost(boolean groupFormed, boolean isGroupOwner,
                                           String groupOwnerHost) {
        if (!groupFormed || isGroupOwner || !isUsableIpv4(groupOwnerHost)) return null;
        return groupOwnerHost.trim();
    }

    /**
     * Strict dotted-quad check: four decimal octets 0–255, no leading zeros
     * (some parsers read those as octal), and not the unspecified 0.0.0.0.
     */
    public static boolean isUsableIpv4(String host) {
        if (host == null) return false;
        String[] parts = host.trim().split("\\.", -1);
        if (parts.length != 4) return false;
        boolean allZero = true;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return false;
            if (part.length() > 1 && part.charAt(0) == '0') return false;
            int value = 0;
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                if (c < '0' || c > '9') return false;
                value = value * 10 + (c - '0');
            }
            if (value > 255) return false;
            if (value != 0) allZero = false;
        }
        return !allZero;
    }

    /** MAC address as WifiP2pDevice.deviceAddress reports it: aa:bb:cc:dd:ee:ff. */
    public static boolean isValidDeviceAddress(String address) {
        if (address == null) return false;
        String[] parts = address.trim().split(":", -1);
        if (parts.length != 6) return false;
        for (String part : parts) {
            if (part.length() != 2) return false;
            for (int i = 0; i < 2; i++) {
                char c = part.charAt(i);
                boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                        || (c >= 'A' && c <= 'F');
                if (!hex) return false;
            }
        }
        return true;
    }

    /** Arabic message for a WifiP2pManager.ActionListener failure reason. */
    public static String errorMessageAr(int reason) {
        return errorMessageAr(reason, Build.VERSION.SDK_INT);
    }

    public static String errorMessageAr(int reason, int sdkInt) {
        switch (reason) {
            case WifiP2pManager.P2P_UNSUPPORTED:
                return "هذا الهاتف لا يدعم Wi-Fi Direct. استخدم نقطة اتصال الهاتف أو الواي فاي نفسه بدلًا من ذلك.";
            case WifiP2pManager.BUSY:
                return "Wi-Fi Direct مشغول الآن (بحث أو اتصال جارٍ). انتظر ثواني ثم حاول من جديد.";
            case WifiP2pManager.NO_SERVICE_REQUESTS:
                return "لا توجد طلبات خدمة نشطة في Wi-Fi Direct. أعد البحث عن الأجهزة.";
            case WifiP2pManager.ERROR:
            default:
                return sdkInt >= 33
                        ? "فشل Wi-Fi Direct. تأكد أن الواي فاي يعمل على الهاتفين وأنهما قريبان، ثم حاول من جديد."
                        : "فشل Wi-Fi Direct. تأكد أن الواي فاي وزر «الموقع» يعملان على الهاتفين وأنهما قريبان، ثم حاول من جديد.";
        }
    }

    /** Arabic label for a WifiP2pDevice status. */
    public static String deviceStatusAr(int status) {
        switch (status) {
            case WifiP2pDevice.CONNECTED: return "متصل";
            case WifiP2pDevice.INVITED: return "جارٍ الاتصال…";
            case WifiP2pDevice.FAILED: return "فشل الاتصال به";
            case WifiP2pDevice.AVAILABLE: return "متاح";
            case WifiP2pDevice.UNAVAILABLE: return "غير متاح";
            default: return "حالة غير معروفة";
        }
    }

    /**
     * Deduplicate by address (keeping the most useful status), drop entries
     * without a valid address, and sort connected → available → invited →
     * failed → unavailable, then by name. Input is not modified.
     */
    public static List<Peer> normalizePeers(List<Peer> peers) {
        Map<String, Peer> byAddress = new LinkedHashMap<>();
        if (peers != null) {
            for (Peer peer : peers) {
                if (peer == null || !isValidDeviceAddress(peer.address)) continue;
                String key = peer.address.toLowerCase(Locale.US);
                Peer kept = byAddress.get(key);
                if (kept == null || statusRank(peer.status) < statusRank(kept.status)) {
                    byAddress.put(key, peer);
                }
            }
        }
        List<Peer> result = new ArrayList<>(byAddress.values());
        result.sort(Comparator
                .comparingInt((Peer p) -> statusRank(p.status))
                .thenComparing(p -> p.displayName(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(p -> p.address.toLowerCase(Locale.US)));
        return result;
    }

    private static int statusRank(int status) {
        switch (status) {
            case WifiP2pDevice.CONNECTED: return 0;
            case WifiP2pDevice.AVAILABLE: return 1;
            case WifiP2pDevice.INVITED: return 2;
            case WifiP2pDevice.FAILED: return 3;
            case WifiP2pDevice.UNAVAILABLE: return 4;
            default: return 5;
        }
    }

    // ------------------------------------------------------------------
    // Instance wrapper around WifiP2pManager.
    // ------------------------------------------------------------------

    private final Context appContext;
    private final Listener listener;
    private final WifiP2pManager manager; // null when unsupported
    private volatile WifiP2pManager.Channel channel;
    private volatile boolean closed;
    private boolean channelRetried;
    private boolean receiverRegistered;
    private volatile boolean discovering;
    private volatile GroupState groupState = GroupState.none();
    private volatile List<Peer> peers = Collections.emptyList();
    private String lastPeersSignature = "";
    private volatile boolean pendingConnectOrCreate;
    private volatile boolean weCreatedGroup;

    private final WifiP2pManager.ChannelListener channelListener =
            new WifiP2pManager.ChannelListener() {
        @Override public void onChannelDisconnected() {
        if (closed || manager == null) return;
        if (!channelRetried) {
            // The framework dropped our channel (Wi-Fi restart, etc.).
            // Re-initialize once; a second drop is reported, never looped.
            channelRetried = true;
            try {
                channel = manager.initialize(appContext, Looper.getMainLooper(),
                        channelListener);
                listener.onInfo("أُعيد تهيئة اتصال Wi-Fi Direct.");
                return;
            } catch (RuntimeException ignored) {
                // fall through to the error below
            }
        }
        channel = null;
        listener.onError("انقطعت قناة Wi-Fi Direct. أغلق التطبيق وافتحه من جديد.");
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (action == null || closed) return;
            switch (action) {
                case WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION: {
                    int state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE,
                            WifiP2pManager.WIFI_P2P_STATE_DISABLED);
                    boolean enabled = state == WifiP2pManager.WIFI_P2P_STATE_ENABLED;
                    if (!enabled) {
                        discovering = false;
                        updateGroupState(GroupState.none());
                    }
                    listener.onP2pStateChanged(enabled);
                    break;
                }
                case WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION:
                    // Extras are not trusted; ask the manager for the truth.
                    requestPeersInternal(false);
                    break;
                case WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION:
                    requestConnectionInfoInternal(false);
                    break;
                case WifiP2pManager.WIFI_P2P_DISCOVERY_CHANGED_ACTION: {
                    int state = intent.getIntExtra(
                            WifiP2pManager.EXTRA_DISCOVERY_STATE,
                            WifiP2pManager.WIFI_P2P_DISCOVERY_STOPPED);
                    discovering = state == WifiP2pManager.WIFI_P2P_DISCOVERY_STARTED;
                    listener.onDiscoveryChanged(discovering);
                    break;
                }
                case WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION: {
                    WifiP2pDevice device = thisDeviceExtra(intent);
                    if (device != null) {
                        String name = device.deviceName == null
                                ? "" : device.deviceName.trim();
                        listener.onThisDeviceChanged(
                                name.isEmpty() ? "جهاز بدون اسم" : name,
                                device.deviceAddress == null ? "" : device.deviceAddress);
                    }
                    break;
                }
                default:
                    break;
            }
        }
    };

    public WifiDirect(Context context, Listener listener) {
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
        this.listener = listener != null ? listener : new Listener() { };
        WifiP2pManager found = null;
        try {
            found = (WifiP2pManager) appContext.getSystemService(Context.WIFI_P2P_SERVICE);
        } catch (RuntimeException ignored) {
            found = null;
        }
        this.manager = found;
        if (manager != null) {
            try {
                channel = manager.initialize(appContext, Looper.getMainLooper(),
                        channelListener);
            } catch (RuntimeException e) {
                channel = null;
            }
        }
    }

    /** True when the hardware/service exists and the channel is alive. */
    public boolean isSupported() {
        return manager != null && channel != null
                && appContext.getPackageManager()
                        .hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT);
    }

    /** Permission the caller must hold (and request at runtime) right now. */
    public String requiredPermission() {
        return requiredPermissionForSdk(Build.VERSION.SDK_INT);
    }

    public boolean hasPermission() {
        return appContext.checkSelfPermission(requiredPermission())
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Register the broadcast receiver (call from onResume). Idempotent.
     * Also refreshes peers/group state so a returning screen is not stale.
     */
    public boolean start() {
        if (closed) {
            listener.onError("أُغلق Wi-Fi Direct نهائيًا. أنشئ نسخة جديدة لاستخدامه.");
            return false;
        }
        if (manager == null || channel == null) {
            listener.onError(errorMessageAr(WifiP2pManager.P2P_UNSUPPORTED));
            return false;
        }
        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION);
            filter.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);
            filter.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
            filter.addAction(WifiP2pManager.WIFI_P2P_DISCOVERY_CHANGED_ACTION);
            filter.addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION);
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    // These are system broadcasts; the handler only triggers
                    // authoritative manager queries, so a spoofed broadcast
                    // can do no more than refresh real state.
                    appContext.registerReceiver(receiver, filter,
                            Context.RECEIVER_EXPORTED);
                } else {
                    appContext.registerReceiver(receiver, filter);
                }
                receiverRegistered = true;
            } catch (RuntimeException e) {
                listener.onError("تعذر بدء مراقبة Wi-Fi Direct. أغلق التطبيق وافتحه من جديد.");
                return false;
            }
        }
        if (hasPermission()) {
            requestPeersInternal(false);
            requestConnectionInfoInternal(false);
        }
        return true;
    }

    /** Unregister the receiver (call from onPause). Idempotent, never throws. */
    public void stop() {
        if (!receiverRegistered) return;
        receiverRegistered = false;
        try {
            appContext.unregisterReceiver(receiver);
        } catch (IllegalArgumentException ignored) {
            // Already unregistered by the framework; nothing leaked.
        }
    }

    /**
     * Final shutdown: stop listening for broadcasts, halt discovery,
     * remove the P2P group (or cancel a pending connection), and close
     * the channel (API 27+). A group formed for WALIBRA must never
     * outlive the screen that created it, so close() always cleans it
     * up; call {@link #disconnect()} first only when the UI needs the
     * disconnect result reported. Idempotent, never throws.
     */
    public void close() {
        if (closed) return;
        closed = true;
        stop();
        WifiP2pManager.Channel ch = channel;
        channel = null;
        if (manager != null && ch != null) {
            try {
                manager.stopPeerDiscovery(ch, silentListener());
            } catch (RuntimeException ignored) { }
            if (shouldRemoveGroupOnClose(groupState.groupFormed,
                    pendingConnectOrCreate)) {
                try {
                    if (groupState.groupFormed) {
                        manager.removeGroup(ch, silentListener());
                    } else {
                        manager.cancelConnect(ch, silentListener());
                    }
                } catch (RuntimeException ignored) { }
            }
            if (Build.VERSION.SDK_INT >= 27) {
                try {
                    ch.close();
                } catch (LinkageError | RuntimeException ignored) { }
            }
        }
        pendingConnectOrCreate = false;
        weCreatedGroup = false;
        discovering = false;
        groupState = GroupState.none();
    }

    /** Leave the group and shut down; the onDestroy one-liner. */
    public void disconnectAndClose() {
        disconnect();
        close();
    }

    public boolean isStarted() { return receiverRegistered; }
    public boolean isDiscovering() { return discovering; }
    public List<Peer> getPeers() { return peers; }
    public GroupState getGroupState() { return groupState; }
    public boolean isGroupFormed() { return groupState.groupFormed; }
    public boolean isGroupOwner() { return groupState.isGroupOwner; }

    /** Group owner's address, or null when there is no group (yet). */
    public InetAddress getGroupOwnerAddress() {
        return groupState.groupOwnerAddress;
    }

    public String getGroupOwnerHost() {
        return groupState.groupOwnerHost;
    }

    /**
     * Start scanning for nearby phones. Results stream into
     * {@link Listener#onPeersChanged(List)}; discovery also makes this phone
     * visible to the other one. Android stops discovery on its own after a
     * while — call again to rescan.
     */
    public boolean startDiscovery() {
        WifiP2pManager.Channel ch = readyChannel(true);
        if (ch == null) return false;
        try {
            manager.discoverPeers(ch, actionListener(
                    "جارٍ البحث عن الهاتف الآخر… تأكد أنه فتح التطبيق أيضًا.",
                    "تعذر بدء البحث عن الأجهزة. "));
            return true;
        } catch (SecurityException e) {
            listener.onError(permissionRationaleAr(Build.VERSION.SDK_INT));
            return false;
        }
    }

    public boolean stopDiscovery() {
        WifiP2pManager.Channel ch = readyChannel(false);
        if (ch == null) return false;
        try {
            manager.stopPeerDiscovery(ch, actionListener(null,
                    "تعذر إيقاف البحث. "));
            return true;
        } catch (SecurityException e) {
            return false;
        }
    }

    /** Re-read the peer list now (also happens automatically on changes). */
    public boolean requestPeers() {
        return requestPeersInternal(true);
    }

    private boolean requestPeersInternal(boolean loud) {
        WifiP2pManager.Channel ch = loud ? readyChannel(true) : quietChannel();
        if (ch == null) return false;
        try {
            manager.requestPeers(ch, deviceList -> {
                List<Peer> found = new ArrayList<>();
                if (deviceList != null) {
                    for (WifiP2pDevice device : deviceList.getDeviceList()) {
                        if (device != null) {
                            found.add(new Peer(device.deviceName,
                                    device.deviceAddress, device.status));
                        }
                    }
                }
                List<Peer> normalized = normalizePeers(found);
                peers = Collections.unmodifiableList(normalized);
                StringBuilder signature = new StringBuilder();
                for (Peer peer : normalized) {
                    signature.append(peer.address).append('|')
                            .append(peer.status).append('|')
                            .append(peer.name).append(';');
                }
                if (!signature.toString().equals(lastPeersSignature)) {
                    lastPeersSignature = signature.toString();
                    listener.onPeersChanged(peers);
                }
            });
            return true;
        } catch (SecurityException e) {
            if (loud) listener.onError(permissionRationaleAr(Build.VERSION.SDK_INT));
            return false;
        }
    }

    /**
     * Connect to a discovered peer (or join the group it owns).
     * {@code groupOwnerIntent} 15 = "I should be owner/listen",
     * 0 = "I should be client/dial"; joining an existing group always makes
     * this device the client regardless. Success here only means the request
     * was sent — the other phone may show an accept prompt, and the group is
     * ready only when {@link Listener#onGroupFormed(GroupState)} fires.
     */
    public boolean connect(Peer peer, int groupOwnerIntent) {
        return peer != null && connect(peer.address, groupOwnerIntent);
    }

    public boolean connect(String deviceAddress, int groupOwnerIntent) {
        if (!isValidDeviceAddress(deviceAddress)) {
            listener.onError("عنوان الجهاز غير صالح. ابحث عن الأجهزة من جديد واختر الهاتف الآخر.");
            return false;
        }
        WifiP2pManager.Channel ch = readyChannel(true);
        if (ch == null) return false;
        WifiP2pConfig config = new WifiP2pConfig();
        config.deviceAddress = deviceAddress.trim();
        config.groupOwnerIntent = clampGroupOwnerIntent(groupOwnerIntent);
        // Push-button only, never a WPS PIN. Prefer the passphrase path
        // (connectWithPassphrase) on API 29+ when a QR secret is available.
        config.wps.setup = secureWpsSetup();
        pendingConnectOrCreate = true;
        try {
            manager.connect(ch, config, actionListener(
                    "جارٍ الاتصال بالهاتف الآخر… وافق على طلب الاتصال إن ظهر عليه.",
                    "تعذر بدء الاتصال بالهاتف الآخر. ",
                    this::cleanupAfterFailedConnect));
            return true;
        } catch (SecurityException e) {
            pendingConnectOrCreate = false;
            listener.onError(permissionRationaleAr(Build.VERSION.SDK_INT));
            return false;
        }
    }

    /**
     * Join a named WPA2 group by passphrase (API 29+), the strong
     * alternative to WPS: the passphrase is a random secret carried in
     * the pairing QR, persistent mode is off, and no accept prompt on
     * the owner can be tapped by a stranger. Pair with
     * {@link #createGroup(String, String)} on the sender.
     */
    public boolean connectWithPassphrase(String networkName, String passphrase) {
        if (!isValidGroupNetworkName(networkName)
                || !isValidGroupPassphrase(passphrase)) {
            listener.onError("بيانات مجموعة Wi-Fi Direct غير صالحة. امسح رمز الاقتران من جديد.");
            return false;
        }
        if (Build.VERSION.SDK_INT < 29) {
            listener.onError("الاتصال بعبارة مرور Wi-Fi Direct يحتاج أندرويد 10 أو أحدث. استخدم البحث والاتصال العادي ثم وافق على الطلب.");
            return false;
        }
        WifiP2pManager.Channel ch = readyChannel(true);
        if (ch == null) return false;
        WifiP2pConfig config = new WifiP2pConfig.Builder()
                .setNetworkName(networkName)
                .setPassphrase(passphrase)
                .enablePersistentMode(false)
                .build();
        pendingConnectOrCreate = true;
        try {
            manager.connect(ch, config, actionListener(
                    "جارٍ الاتصال بمجموعة الهاتف الآخر بعبارة المرور…",
                    "تعذر الاتصال بمجموعة الهاتف الآخر. ",
                    this::cleanupAfterFailedConnect));
            return true;
        } catch (SecurityException e) {
            pendingConnectOrCreate = false;
            listener.onError(permissionRationaleAr(Build.VERSION.SDK_INT));
            return false;
        }
    }

    /** A failed connect must not leave a half-open invitation behind. */
    private void cleanupAfterFailedConnect() {
        pendingConnectOrCreate = false;
        WifiP2pManager.Channel ch = channel;
        if (manager != null && ch != null && !groupState.groupFormed) {
            try {
                manager.cancelConnect(ch, silentListener());
            } catch (RuntimeException ignored) { }
        }
    }

    /**
     * Create a group with this device as owner (the deterministic WALIBRA
     * setup: sender creates, receiver discovers and connects). Ready when
     * {@link Listener#onGroupFormed(GroupState)} fires with isGroupOwner.
     */
    public boolean createGroup() {
        if (groupState.groupFormed) {
            listener.onInfo(groupState.isGroupOwner
                    ? "المجموعة قائمة وهذا الجهاز مالكها. انتظر اتصال الهاتف الآخر."
                    : "هذا الجهاز متصل بمجموعة بالفعل. اقطع الاتصال أولًا لإنشاء مجموعة جديدة.");
            return groupState.isGroupOwner;
        }
        WifiP2pManager.Channel ch = readyChannel(true);
        if (ch == null) return false;
        pendingConnectOrCreate = true;
        weCreatedGroup = true;
        try {
            manager.createGroup(ch, actionListener(
                    "جارٍ إنشاء مجموعة Wi-Fi Direct… على الهاتف الآخر ابحث ثم اتصل بهذا الجهاز.",
                    "تعذر إنشاء المجموعة. ",
                    this::cleanupAfterFailedCreate));
            return true;
        } catch (SecurityException e) {
            pendingConnectOrCreate = false;
            weCreatedGroup = false;
            listener.onError(permissionRationaleAr(Build.VERSION.SDK_INT));
            return false;
        }
    }

    /**
     * Create a named WPA2 group with a random passphrase (API 29+),
     * persistent mode off so the group is not remembered after
     * disconnect. Carry {@code networkName} + {@code passphrase} in the
     * pairing QR; the receiver joins with
     * {@link #connectWithPassphrase}. This replaces WPS entirely.
     */
    public boolean createGroup(String networkName, String passphrase) {
        if (groupState.groupFormed) {
            listener.onInfo(groupState.isGroupOwner
                    ? "المجموعة قائمة وهذا الجهاز مالكها. انتظر اتصال الهاتف الآخر."
                    : "هذا الجهاز متصل بمجموعة بالفعل. اقطع الاتصال أولًا لإنشاء مجموعة جديدة.");
            return groupState.isGroupOwner;
        }
        if (!isValidGroupNetworkName(networkName)
                || !isValidGroupPassphrase(passphrase)) {
            listener.onError("بيانات مجموعة Wi-Fi Direct غير صالحة. حاول من جديد.");
            return false;
        }
        if (Build.VERSION.SDK_INT < 29) {
            listener.onError("إنشاء مجموعة بعبارة مرور يحتاج أندرويد 10 أو أحدث. استخدم إنشاء المجموعة العادي ثم وافق على طلب الاتصال.");
            return false;
        }
        WifiP2pManager.Channel ch = readyChannel(true);
        if (ch == null) return false;
        WifiP2pConfig config = new WifiP2pConfig.Builder()
                .setNetworkName(networkName)
                .setPassphrase(passphrase)
                .enablePersistentMode(false)
                .build();
        pendingConnectOrCreate = true;
        weCreatedGroup = true;
        try {
            manager.createGroup(ch, config, actionListener(
                    "جارٍ إنشاء مجموعة Wi-Fi Direct بعبارة مرور… امسح الرمز على الهاتف الآخر للاتصال.",
                    "تعذر إنشاء المجموعة. ",
                    this::cleanupAfterFailedCreate));
            return true;
        } catch (SecurityException e) {
            pendingConnectOrCreate = false;
            weCreatedGroup = false;
            listener.onError(permissionRationaleAr(Build.VERSION.SDK_INT));
            return false;
        }
    }

    /** A failed create must not leave a group we own lingering. */
    private void cleanupAfterFailedCreate() {
        pendingConnectOrCreate = false;
        WifiP2pManager.Channel ch = channel;
        if (manager != null && ch != null && weCreatedGroup
                && groupState.groupFormed) {
            try {
                manager.removeGroup(ch, silentListener());
            } catch (RuntimeException ignored) { }
        }
        weCreatedGroup = false;
    }

    /** Cancel a connection attempt that has not formed a group yet. */
    public boolean cancelConnect() {
        WifiP2pManager.Channel ch = readyChannel(false);
        if (ch == null) return false;
        pendingConnectOrCreate = false;
        try {
            manager.cancelConnect(ch, actionListener("أُلغي طلب الاتصال.",
                    "تعذر إلغاء طلب الاتصال. "));
            return true;
        } catch (SecurityException e) {
            return false;
        }
    }

    /**
     * Leave the group (owner: dissolves it for everyone; client: leaves), or
     * cancel a pending connection when no group exists yet. Cleanup is never
     * blocked by a missing permission.
     */
    public boolean disconnect() {
        WifiP2pManager.Channel ch = readyChannel(false);
        if (ch == null) return false;
        boolean wasFormed = groupState.groupFormed;
        WifiP2pManager.ActionListener done = new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() {
                discovering = false;
                pendingConnectOrCreate = false;
                weCreatedGroup = false;
                updateGroupState(GroupState.none());
                listener.onInfo("قُطع اتصال Wi-Fi Direct.");
            }

            @Override public void onFailure(int reason) {
                // State may still have changed; re-read the truth quietly.
                requestConnectionInfoInternal(false);
                listener.onError("تعذر قطع الاتصال. " + errorMessageAr(reason));
            }
        };
        try {
            if (wasFormed) manager.removeGroup(ch, done);
            else manager.cancelConnect(ch, done);
            return true;
        } catch (SecurityException e) {
            listener.onError("تعذر قطع الاتصال. " + permissionRationaleAr(
                    Build.VERSION.SDK_INT));
            return false;
        }
    }

    /** Re-read group state now; notifies only if it actually changed. */
    public boolean requestConnectionInfo() {
        return requestConnectionInfoInternal(true);
    }

    private boolean requestConnectionInfoInternal(boolean loud) {
        WifiP2pManager.Channel ch = loud ? readyChannel(true) : quietChannel();
        if (ch == null) return false;
        try {
            manager.requestConnectionInfo(ch, (WifiP2pInfo info) -> {
                if (info == null || !info.groupFormed) {
                    updateGroupState(GroupState.none());
                } else {
                    updateGroupState(GroupState.of(true, info.isGroupOwner,
                            info.groupOwnerAddress));
                }
            });
            return true;
        } catch (SecurityException e) {
            if (loud) listener.onError(permissionRationaleAr(Build.VERSION.SDK_INT));
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Internals.
    // ------------------------------------------------------------------

    private void updateGroupState(GroupState next) {
        GroupState previous = groupState;
        if (previous.equals(next)) return;
        groupState = next;
        if (next.groupFormed) {
            pendingConnectOrCreate = false;
            listener.onGroupFormed(next);
        } else if (previous.groupFormed) {
            pendingConnectOrCreate = false;
            weCreatedGroup = false;
            listener.onGroupLost();
        }
    }

    /** Channel for a user-initiated op; explains refusals in Arabic. */
    private WifiP2pManager.Channel readyChannel(boolean needsPermission) {
        if (closed) {
            listener.onError("أُغلق Wi-Fi Direct نهائيًا. أنشئ نسخة جديدة لاستخدامه.");
            return null;
        }
        if (manager == null || channel == null) {
            listener.onError(errorMessageAr(WifiP2pManager.P2P_UNSUPPORTED));
            return null;
        }
        if (needsPermission && !hasPermission()) {
            listener.onError(permissionRationaleAr(Build.VERSION.SDK_INT));
            return null;
        }
        return channel;
    }

    /** Channel for background refreshes; stays silent when unavailable. */
    private WifiP2pManager.Channel quietChannel() {
        if (closed || manager == null || channel == null || !hasPermission()) {
            return null;
        }
        return channel;
    }

    private WifiP2pManager.ActionListener actionListener(String successAr,
                                                         String failurePrefixAr) {
        return actionListener(successAr, failurePrefixAr, null);
    }

    private WifiP2pManager.ActionListener actionListener(String successAr,
                                                         String failurePrefixAr,
                                                         Runnable onFailureCleanup) {
        return new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() {
                if (successAr != null) listener.onInfo(successAr);
            }

            @Override public void onFailure(int reason) {
                if (onFailureCleanup != null) onFailureCleanup.run();
                listener.onError(failurePrefixAr + errorMessageAr(reason));
            }
        };
    }

    private static WifiP2pManager.ActionListener silentListener() {
        return new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() { }
            @Override public void onFailure(int reason) { }
        };
    }

    @SuppressWarnings("deprecation")
    private static WifiP2pDevice thisDeviceExtra(Intent intent) {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                return intent.getParcelableExtra(
                        WifiP2pManager.EXTRA_WIFI_P2P_DEVICE, WifiP2pDevice.class);
            }
            return intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
