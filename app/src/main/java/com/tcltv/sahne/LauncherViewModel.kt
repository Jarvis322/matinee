package com.tcltv.sahne

import android.app.Application
import android.app.ActivityOptions
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.asImageBitmap
import com.tcltv.sahne.data.KeyAction
import com.tcltv.sahne.data.KeyBinding
import com.tcltv.sahne.data.KeyBindingStore
import com.tcltv.sahne.data.PressType
import com.tcltv.sahne.system.BackgroundApps
import com.tcltv.sahne.system.HomeKeyGuard
import com.tcltv.sahne.system.InputSwitcher
import com.tcltv.sahne.system.PhoneNotificationService
import com.tcltv.sahne.system.PhoneNotifications
import com.tcltv.sahne.system.HomeKeyWatchdog
import com.tcltv.sahne.system.LocalAdb
import com.tcltv.sahne.system.Screensaver
import com.tcltv.sahne.update.SelfUpdate
import com.tcltv.sahne.update.SelfUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tcltv.sahne.data.AppCatalog
import com.tcltv.sahne.data.UserImages
import com.tcltv.sahne.data.HomeApps
import com.tcltv.sahne.data.AppRow
import com.tcltv.sahne.data.HomeLayout
import com.tcltv.sahne.data.FolderEdits
import com.tcltv.sahne.airplay.AirPlayReceiver
import com.tcltv.sahne.airplay.AirPlayService
import com.tcltv.sahne.airplay.AirPlayState
import com.tcltv.sahne.data.ImageImport
import com.tcltv.sahne.data.PhotoWallpaper
import com.tcltv.sahne.data.PickedImage
import com.tcltv.sahne.data.PinKind
import com.tcltv.sahne.data.AppOverride
import com.tcltv.sahne.data.BuiltinWallpaper
import com.tcltv.sahne.data.ResolvedWallpaper
import com.tcltv.sahne.data.WallpaperKey
import com.tcltv.sahne.data.WallpaperResolver
import com.tcltv.sahne.data.CleanResult
import com.tcltv.sahne.data.CurrentWeather
import com.tcltv.sahne.data.DeviceLogo
import com.tcltv.sahne.data.HdmiInput
import com.tcltv.sahne.data.InputCatalog
import com.tcltv.sahne.data.RawHdmiInput
import com.tcltv.sahne.data.LastPlayed
import com.tcltv.sahne.data.TmdbArtwork
import com.tcltv.sahne.data.LiveTvCatalog
import com.tcltv.sahne.data.LiveTvInput
import com.tcltv.sahne.data.MediaHistory
import com.tcltv.sahne.data.WatchNext
import com.tcltv.sahne.system.PhoneRemote
import com.tcltv.sahne.system.SleepTimer
import com.tcltv.sahne.data.ProfilePhoto
import com.tcltv.sahne.system.Connection
import com.tcltv.sahne.system.HomeKeyService
import com.tcltv.sahne.system.NetworkStatus
import com.tcltv.sahne.system.RecentApps
import com.tcltv.sahne.system.RecentTask
import com.tcltv.sahne.system.SpeedTest
import com.tcltv.sahne.system.PlayStoreUpdate
import com.tcltv.sahne.system.ReceiverMonitor
import com.tcltv.sahne.system.ReceiverState
import com.tcltv.sahne.system.ReceiverStatus
import com.tcltv.sahne.system.PlayStoreUpdates
import com.tcltv.sahne.system.TvNotificationListener
import com.tcltv.sahne.data.LaunchableApp
import com.tcltv.sahne.data.LauncherSettings
import com.tcltv.sahne.data.MemorySnapshot
import com.tcltv.sahne.data.MemoryStatus
import com.tcltv.sahne.data.SettingsStore
import com.tcltv.sahne.data.TemperatureUnit
import com.tcltv.sahne.data.WeatherClient
import com.tcltv.sahne.data.WeatherLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.Locale

sealed interface WeatherUiState {
    data object Loading : WeatherUiState
    data class Ready(val weather: CurrentWeather) : WeatherUiState
    data object Unavailable : WeatherUiState
}

sealed interface Notice {
    val id: String
    val time: Long

    data class PlayUpdate(val update: PlayStoreUpdate) : Notice {
        override val id: String get() = update.id
        override val time: Long get() = update.postedAt
    }

    data class NewDevice(
        override val id: String,
        override val time: Long,
        val inputId: String,
        val deviceName: String,
        val portLabel: String,
        val logo: DeviceLogo,
    ) : Notice

    data class MemoryHigh(override val id: String, override val time: Long, val percent: Int, val threshold: Int) : Notice

    /** A message sent to this TV's ntfy topic. */
    data class PhoneMessage(val message: PhoneNotifications.Message) : Notice {
        override val id: String get() = "ntfy:${message.id}"
        override val time: Long get() = message.time
    }

    /** A newer Matinee on GitHub; only the GitHub build ever has one. */
    data class AppUpdate(val update: SelfUpdate) : Notice {
        override val id: String get() = "self-update:${update.version}"
        override val time: Long get() = update.publishedAt
    }
}

/** Why the Home button no longer opens Matinee although the user turned it on. */
enum class HomeKeyProblem {
    /** Still switched on, but Android stopped the service and won't start it again. */
    STOPPED,

    /** Taken off Android's list of enabled services without the user. */
    SWITCHED_OFF,
}

enum class UpdateCheck { IDLE, CHECKING, UP_TO_DATE, FAILED }

data class ContinueItem(val entry: LastPlayed, val app: LaunchableApp)

/** The app switcher's list; null in the view model while the switcher is closed. */
sealed interface SwitcherState {
    data object Loading : SwitcherState
    data object NeedsAdb : SwitcherState
    data class Ready(val apps: List<RecentApp>) : SwitcherState
}

data class RecentApp(val app: LaunchableApp, val task: RecentTask)

sealed interface BackgroundAppsState {
    data object Loading : BackgroundAppsState

    /** The list comes from Automatic ADB, which isn't set up or reachable. */
    data object NeedsAdb : BackgroundAppsState
    data class Ready(val apps: List<LaunchableApp>) : BackgroundAppsState
}

sealed interface AdbSetupState {
    data object Idle : AdbSetupState
    data object Connecting : AdbSetupState
    data object Ready : AdbSetupState
    data class Failed(val reason: LocalAdb.SetupResult) : AdbSetupState
}

sealed interface SpeedState {
    data object Idle : SpeedState
    data object Measuring : SpeedState
    data class Done(val mbps: Double, val measuredAt: Long) : SpeedState
    data object Failed : SpeedState
}

sealed interface CitySearchState {
    data object Idle : CitySearchState
    data object Searching : CitySearchState
    data class Results(val cities: List<WeatherLocation>) : CitySearchState
    data object Failed : CitySearchState
}

class LauncherViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsStore = SettingsStore(application)
    private val appCatalog = AppCatalog(application)
    private val inputCatalog = InputCatalog(application)
    private val liveTvCatalog = LiveTvCatalog(application)
    private val weatherClient = WeatherClient()
    private val memoryStatus = MemoryStatus(application)
    private val airPlayMonitor = ReceiverMonitor(application, ReceiverMonitor.AIRPLAY_PACKAGES)
    private val googleCastMonitor = ReceiverMonitor(application, ReceiverMonitor.GOOGLE_CAST_PACKAGES)
    private val profilePhoto = ProfilePhoto(application)
    private val networkStatus = NetworkStatus(application)
    private val speedTest = SpeedTest()
    private val mediaHistory = MediaHistory.get(application)
    private val homeKeyGuard = HomeKeyGuard(application)
    private val localAdb = LocalAdb(application)
    private val screensaver = Screensaver(application)
    private val keyBindingStore = KeyBindingStore(application)
    private val backgroundApps = BackgroundApps(localAdb, application.packageName)
    private val recentApps = RecentApps(localAdb, application.packageName)
    private val inputSwitcher = InputSwitcher(application, localAdb)

    val settings: StateFlow<LauncherSettings> = settingsStore.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, LauncherSettings())

    private val userImages = UserImages(application)
    private val imageImport = ImageImport(application)
    private val wallpaperResolver = WallpaperResolver(application, userImages)
    private val homeApps = HomeApps(application, userImages)
    val gate = ParentalGate(settings, settingsStore)

    /** Every app the catalog found, with the user's names, pictures and locks applied. */
    private val decoratedApps: StateFlow<List<LaunchableApp>> = combine(
        appCatalog.apps,
        settings.map { it.appOverrides }.distinctUntilChanged(),
    ) { apps, overrides -> homeApps.decorate(apps, overrides) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** What the home screen orders and shows: apps that sit in a folder are replaced by the folder's own card. */
    private val allApps: StateFlow<List<LaunchableApp>> = combine(
        decoratedApps,
        settings.map { it.folders }.distinctUntilChanged(),
    ) { apps, folders -> homeApps.withFolders(apps, folders) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val apps: StateFlow<List<LaunchableApp>> = combine(allApps, settings) { apps, s -> AppCatalog.ordered(apps, s) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val appsForSettings: StateFlow<List<LaunchableApp>> = combine(decoratedApps, settings) { apps, s -> AppCatalog.orderedIncludingHidden(apps, s) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The chosen wallpaper, drawn once at screen size; null when the colour follows the focused app. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val wallpaper: StateFlow<ResolvedWallpaper?> = settings.map { it.wallpaper }.distinctUntilChanged()
        .mapLatest { key -> if (key.isEmpty()) null else wallpaperResolver.resolve(key) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun wallpaperPreview(wallpaper: BuiltinWallpaper, width: Int) = wallpaperResolver.preview(wallpaper, width)

    fun userWallpaperPreview(file: String, width: Int) = wallpaperResolver.userPreview(file, width)


    fun photoWallpaperPreview(wallpaper: PhotoWallpaper, width: Int) = wallpaperResolver.photoPreview(wallpaper, width)

    val photoWallpapers: List<PhotoWallpaper> = PhotoWallpaper.available(application)

    fun setWallpaper(key: String) = update { setWallpaper(key) }

    /** Adds a picture from the gallery to the wallpapers and makes it the current one. */
    fun importWallpaper(image: PickedImage) {
        viewModelScope.launch {
            val name = "wallpaper_${System.currentTimeMillis()}.jpg"
            // 2560 on the long side keeps a photo sharp on a 4K TV without holding the original's megapixels.
            if (!imageImport.importTo(image, userImages.file(name), WALLPAPER_MAX_SIDE, keepAlpha = false)) return@launch
            customizeLock.withLock {
                settingsStore.setUserWallpapers(settings.first().userWallpapers + name)
                settingsStore.setWallpaper(WallpaperKey.user(name))
            }
        }
    }

    fun removeWallpaper(file: String) = update {
        customizeLock.withLock {
            val current = settings.first()
            setUserWallpapers(current.userWallpapers - file)
            if (current.wallpaper == WallpaperKey.user(file)) setWallpaper("")
            userImages.delete(file)
        }
    }

    private val _openFolder = MutableStateFlow<String?>(null)
    val openFolderId: StateFlow<String?> = _openFolder.asStateFlow()

    /** The apps inside the open folder, in folder order. */
    val openFolderApps: StateFlow<List<LaunchableApp>> = combine(openFolderId, decoratedApps, settings) { id, apps, s ->
        if (id == null) emptyList() else homeApps.membersOf(id, apps, s.folders)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun closeFolder() {
        _openFolder.value = null
    }

    private val rawInputs: StateFlow<List<RawHdmiInput>> = inputCatalog.rawInputs
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val inputs: StateFlow<List<HdmiInput>> = combine(rawInputs, settings) { raw, s -> InputCatalog.resolve(raw, s) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Bumped on every resume: notification access or the receiver app may have changed while away.
    private val receiverRefresh = MutableStateFlow(0)

    /**
     * Matinee's own receiver when it is on, otherwise the TV's built-in one: with ours running, the TV can take AirPlay
     * even if the maker left it out.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val airPlay: StateFlow<ReceiverStatus> = combine(
        receiverRefresh.flatMapLatest { airPlayMonitor.status },
        AirPlayReceiver.get(application).state,
    ) { builtIn, own ->
        when (own) {
            AirPlayState.MIRRORING -> ReceiverStatus(ReceiverState.PLAYING, canDetectPlayback = true)
            AirPlayState.READY -> ReceiverStatus(ReceiverState.READY, canDetectPlayback = true)
            AirPlayState.OFF, AirPlayState.FAILED -> builtIn
        }
    }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ReceiverStatus(ReceiverState.UNAVAILABLE, canDetectPlayback = false))

    @OptIn(ExperimentalCoroutinesApi::class)
    val googleCast: StateFlow<ReceiverStatus> = receiverRefresh.flatMapLatest { googleCastMonitor.status }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ReceiverStatus(ReceiverState.UNAVAILABLE, canDetectPlayback = false))

    private val watchNext = WatchNext(application)

    /**
     * Last played item per package, from the app's media session or the TV's Watch Next list, whichever is newer;
     * empty when the user turned the feature off.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val lastPlayed: StateFlow<Map<String, LastPlayed>> = settings.map { it.showLastPlayed }.distinctUntilChanged()
        .flatMapLatest { shown ->
            if (!shown) {
                flowOf(emptyMap())
            } else {
                combine(mediaHistory.entries, watchNext.entries) { sessions, shared ->
                    (sessions.keys + shared.keys).associateWith { pkg ->
                        listOfNotNull(sessions[pkg], shared[pkg]).maxBy { it.updatedAt }
                    }
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private val sleepTimer = SleepTimer.get(application)

    val sleepTimerState: StateFlow<SleepTimer.Running?> = sleepTimer.running

    fun canUseSleepTimer(): Boolean = sleepTimer.canTurnOff()

    /** Each press steps through the choices (15 minutes, 30, …); stepping past the last turns the timer off. */
    fun stepSleepTimer() {
        // A check that waits on the TV's adb prompt is still running; another press would stack a second one.
        if (_sleepTimerCheck.value == SleepTimerCheck.Checking) return
        val next = SleepTimer.CHOICES.getOrNull(SleepTimer.CHOICES.indexOf(sleepTimerState.value?.minutes ?: 0) + 1)
        if (next == null) {
            sleepTimer.cancel()
            _sleepTimerCheck.value = SleepTimerCheck.Fine
            return
        }
        _sleepTimerCheck.value = SleepTimerCheck.Checking
        viewModelScope.launch(Dispatchers.IO) {
            _sleepTimerCheck.value = if (sleepTimer.start(next)) SleepTimerCheck.Fine else SleepTimerCheck.Refused
        }
    }

    enum class SleepTimerCheck { Fine, Checking, Refused }

    private val _sleepTimerCheck = MutableStateFlow(SleepTimerCheck.Fine)

    /** Whether the last choice could be set; Refused when the TV turned down Matinee's adb key. */
    val sleepTimerCheck: StateFlow<SleepTimerCheck> = _sleepTimerCheck.asStateFlow()

    private val phoneRemoteServer = PhoneRemote.get(application)

    /** Off until switched on in Settings, and off again when the launcher's process ends. */
    val phoneRemote: StateFlow<PhoneRemote.State> = phoneRemoteServer.state

    fun setPhoneRemote(on: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { phoneRemoteServer.setEnabled(on) }
    }

    fun canPhoneRemotePressKeys(): Boolean = phoneRemoteServer.canPressKeys()

    private val phoneNotifications = PhoneNotifications.get(application)
    val phoneNotificationTopic: StateFlow<String> = phoneNotifications.topic

    /** The address phones post to, ntfy's server and this TV's topic. */
    fun phoneNotificationAddress(): String = phoneNotifications.address

    fun replacePhoneNotificationTopic() = phoneNotifications.replaceTopic()

    /** Whether messages can show as a card over other apps; without it they show as a short toast. */
    fun canShowPhoneNotificationCards(): Boolean = android.provider.Settings.canDrawOverlays(getApplication()) || localAdb.isSetUp()

    suspend fun sendTestPhoneNotification(): Boolean {
        val app = getApplication<Application>()
        return phoneNotifications.sendTest(app.getString(R.string.app_name), app.getString(R.string.phone_notifications_test_text))
    }

    fun hasWatchNextAccess(): Boolean = watchNext.hasAccess()

    fun isWatchNextOffered(): Boolean = watchNext.isOffered()

    fun onWatchNextAccessChanged() = watchNext.onAccessChanged()

    /** Opens the item itself when its app gave a link through Watch Next, else the app, behind its PIN either way. */
    fun openContinue(item: ContinueItem) {
        val deepLink = watchNext.intentFor(item.entry) ?: return launchApp(item.app)
        gate.requireForApp(R.string.pin_reason_app, item.app.isLocked) {
            startSafely(deepLink) || startSafely(appCatalog.launchIntent(item.app))
        }
    }

    fun clearMediaHistory() {
        mediaHistory.clear()
        viewModelScope.launch(Dispatchers.IO) { watchNext.clear() }
        viewModelScope.launch { tmdbArtwork.clear() }
    }

    /** Every built-in tuner with the name given in Settings, hidden ones included, for the Inputs settings. */
    val allLiveTvInputs: StateFlow<List<LiveTvInput>> = combine(liveTvCatalog.tuners, settings) { tuners, s ->
        tuners.map { it.copy(customName = s.inputOverrides[it.id]?.name) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The tuners on the home screen's Inputs row. */
    val liveTvInputs: StateFlow<List<LiveTvInput>> = combine(allLiveTvInputs, settings) { tuners, s ->
        tuners.filter { it.id !in s.hiddenTuners }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun setTunerName(input: LiveTvInput, name: String) = update {
        setInputOverride(input.id, name.takeIf { it.isNotBlank() && it.trim() != input.systemLabel }, null)
    }

    fun setTunerShown(input: LiveTvInput, shown: Boolean) = update { setTunerHidden(input.id, !shown) }

    fun openLiveTv(input: LiveTvInput) = switchTo(liveTvCatalog.tunerIntent(input))

    // The panel, its mini items and the grid hero show the same files, and focus moves ask again each time.
    private val artworkCache = object : LruCache<String, ImageBitmap>(ARTWORK_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    /** Apps' last played items for the Continue watching row, newest first, only for apps still installed. */
    val continueWatching: StateFlow<List<ContinueItem>> = combine(lastPlayed, appsForSettings) { entries, apps ->
        val byPackage = apps.associateBy { it.packageName }
        entries.values
            .sortedByDescending { it.updatedAt }
            .mapNotNull { entry -> byPackage[entry.packageName]?.let { ContinueItem(entry, it) } }
            .take(CONTINUE_LIMIT)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val tmdbArtwork = TmdbArtwork(application)

    /** A wide TMDB backdrop for the item when the setting allows and TMDB knows the title, else null. */
    suspend fun loadBackdrop(entry: LastPlayed): ImageBitmap? {
        if (!settings.value.tmdbArtwork) return null
        val file = tmdbArtwork.backdrop(entry) ?: return null
        val key = "tmdb:${file.path}"
        artworkCache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.path)?.asImageBitmap() }
            ?.also { artworkCache.put(key, it) }
    }

    suspend fun loadArtwork(entry: LastPlayed): ImageBitmap? {
        val path = entry.artworkPath ?: return null
        // The file is rewritten in place when the item changes, so the update time is part of the key.
        val key = "$path@${entry.updatedAt}"
        artworkCache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path)?.asImageBitmap() }
            ?.also { artworkCache.put(key, it) }
    }

    val connection: StateFlow<Connection> = networkStatus.connection
        .stateIn(viewModelScope, SharingStarted.Eagerly, Connection.Offline)

    private val _speed = MutableStateFlow<SpeedState>(SpeedState.Idle)
    val speed: StateFlow<SpeedState> = _speed.asStateFlow()
    private var speedJob: Job? = null

    /** Runs the speed test while the network icon has focus, reusing a recent result instead of re-downloading. */
    fun onNetworkFocusChanged(focused: Boolean) {
        if (!focused) {
            speedJob?.cancel()
            if (_speed.value == SpeedState.Measuring) _speed.value = SpeedState.Idle
            return
        }
        val last = _speed.value
        val fresh = last is SpeedState.Done && System.currentTimeMillis() - last.measuredAt < SPEED_CACHE_MILLIS
        val online = connection.value is Connection.Wifi || connection.value == Connection.Ethernet
        if (fresh || !online || speedJob?.isActive == true) return
        _speed.value = SpeedState.Measuring
        speedJob = viewModelScope.launch {
            _speed.value = try {
                SpeedState.Done(speedTest.measureDownloadMbps(), System.currentTimeMillis())
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                SpeedState.Failed
            }
        }
    }

    fun hasLocationPermission(): Boolean = networkStatus.hasLocationPermission()

    fun openOwnAppDetails(): Boolean {
        val app = getApplication<Application>()
        return startSafely(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun onLocationPermissionChanged() = networkStatus.onLocationPermissionChanged()

    private val _avatar = MutableStateFlow<ImageBitmap?>(null)
    val avatar: StateFlow<ImageBitmap?> = _avatar.asStateFlow()
    val avatarPath: String = profilePhoto.expectedPath

    private val _weather = MutableStateFlow<WeatherUiState>(WeatherUiState.Loading)
    val weather: StateFlow<WeatherUiState> = _weather.asStateFlow()

    // Read off the main thread as soon as the home screen resumes; until then the menu shows nothing used.
    private val _memory = MutableStateFlow(MemorySnapshot(0, 0))
    val memory: StateFlow<MemorySnapshot> = _memory.asStateFlow()

    private val _lastClean = MutableStateFlow<CleanResult?>(null)
    val lastClean: StateFlow<CleanResult?> = _lastClean.asStateFlow()

    private val _cleaning = MutableStateFlow(false)
    val cleaning: StateFlow<Boolean> = _cleaning.asStateFlow()

    private val _citySearch = MutableStateFlow<CitySearchState>(CitySearchState.Idle)
    val citySearch: StateFlow<CitySearchState> = _citySearch.asStateFlow()
    private var citySearchJob: Job? = null

    private val weatherRefreshRequest = MutableStateFlow(0)

    private val localNotices = MutableStateFlow<List<Notice>>(emptyList())
    private val dismissedNotices = MutableStateFlow<Set<String>>(emptySet())
    private val seenNotices = MutableStateFlow<Set<String>>(emptySet())

    val notices: StateFlow<List<Notice>> = combine(
        PlayStoreUpdates.updates,
        SelfUpdater.update,
        combine(localNotices, phoneNotifications.messages) { local, phone -> local + phone.map { Notice.PhoneMessage(it) } },
        dismissedNotices,
        settings,
    ) { play, self, local, dismissed, s ->
        val playNotices = if (s.showPlayUpdates) play.map { Notice.PlayUpdate(it) } else emptyList()
        val selfNotice = listOfNotNull(self?.let { Notice.AppUpdate(it) })
        (selfNotice + playNotices + local).filter { it.id !in dismissed }.sortedByDescending { it.time }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val unreadNotices: StateFlow<Int> = combine(notices, seenNotices) { list, seen -> list.count { it.id !in seen } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    init {
        viewModelScope.launch { runWeatherLoop() }
        viewModelScope.launch { watchForNewDevices() }
        viewModelScope.launch { runAirPlayReceiver() }
        viewModelScope.launch {
            settings.map { it.phoneNotifications }.distinctUntilChanged().collect { enabled ->
                PhoneNotificationService.setRunning(getApplication(), enabled)
            }
        }
        if (localAdb.isSetUp()) HomeKeyWatchdog.schedule(application)
    }

    private val _settingsRequested = MutableStateFlow(false)

    /** Set when a remote key asked for Matinee's settings; the screen opens them (behind the PIN) and clears it. */
    val settingsRequested: StateFlow<Boolean> = _settingsRequested.asStateFlow()

    fun requestSettings() {
        _settingsRequested.value = true
    }

    fun consumeSettingsRequest() {
        _settingsRequested.value = false
    }

    private val _homeRequested = MutableStateFlow(false)

    /** Set when Home is pressed while Matinee is already showing: settings and the app switcher close. */
    val homeRequested: StateFlow<Boolean> = _homeRequested.asStateFlow()

    fun requestHome() {
        dismissSwitcher()
        _homeRequested.value = true
    }

    fun consumeHomeRequest() {
        _homeRequested.value = false
    }

    private val _keyBindings = MutableStateFlow(keyBindingStore.load())
    val keyBindings: StateFlow<List<KeyBinding>> = _keyBindings.asStateFlow()

    /** Gives [keyCode] an action for one kind of press, or with null returns that press to the key's own behaviour. */
    fun setKeyAction(keyCode: Int, press: PressType, action: KeyAction?) {
        val current = _keyBindings.value.firstOrNull { it.keyCode == keyCode }?.actions.orEmpty()
        val actions = if (action == null) current - press else current + (press to action)
        saveKeyBindings(_keyBindings.value.filterNot { it.keyCode == keyCode } + KeyBinding(keyCode, actions))
    }

    fun removeKeyBinding(keyCode: Int) = saveKeyBindings(_keyBindings.value.filterNot { it.keyCode == keyCode })

    private fun saveKeyBindings(bindings: List<KeyBinding>) {
        val kept = bindings.filter { it.actions.isNotEmpty() }
        try {
            keyBindingStore.save(kept)
        } catch (e: IOException) {
            Log.w(TAG, "could not save key bindings: ${e.message}")
            return
        }
        _keyBindings.value = kept
        // The service caches the file; tell it there is a new one.
        getApplication<Application>().sendBroadcast(
            Intent(HomeKeyService.ACTION_BINDINGS_CHANGED).setPackage(getApplication<Application>().packageName),
        )
    }

    /** Asks the Home button service to report the next remote key instead of acting on it. */
    fun startKeyLearning() {
        getApplication<Application>().sendBroadcast(
            Intent(HomeKeyService.ACTION_LEARN_KEY).setPackage(getApplication<Application>().packageName),
        )
    }

    private val _backgroundApps = MutableStateFlow<BackgroundAppsState>(BackgroundAppsState.Loading)
    val backgroundAppsState: StateFlow<BackgroundAppsState> = _backgroundApps.asStateFlow()

    /** Looks up which apps are still running; the shell commands block on a socket, so this runs off the main thread. */
    fun refreshBackgroundApps() {
        viewModelScope.launch {
            val candidates = allApps.value.filter { it.folderId == null }.associateBy { it.packageName }
            val running = withContext(Dispatchers.IO) { backgroundApps.running(candidates.keys) }
            _backgroundApps.value = if (running == null) {
                BackgroundAppsState.NeedsAdb
            } else {
                BackgroundAppsState.Ready(running.mapNotNull { candidates[it] }.sortedBy { it.label.lowercase() })
            }
        }
    }

    /** Closes one app, or with null all of those listed except the ones the user keeps out of cleanups. */
    fun closeBackgroundApp(app: LaunchableApp?) {
        val state = _backgroundApps.value as? BackgroundAppsState.Ready ?: return
        val targets = if (app != null) {
            listOf(app)
        } else {
            state.apps.filter { it.packageName !in settings.value.memoryCleanExclusions }
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { targets.forEach { backgroundApps.close(it.packageName) } }
            // The system takes a moment to drop a stopped app's processes.
            delay(CLOSE_SETTLE_MILLIS)
            refreshBackgroundApps()
            updateMemory(freshMemory())
        }
    }

    private val _switcher = MutableStateFlow<SwitcherState?>(null)
    val switcher: StateFlow<SwitcherState?> = _switcher.asStateFlow()

    /** Opens the app switcher and reads the TV's recent list; the shell call blocks, so it runs off the main thread. */
    fun openSwitcher() {
        _switcher.value = SwitcherState.Loading
        viewModelScope.launch {
            // Opened by a remote key, Matinee may only just have started and still be reading the app list.
            // Apps hidden from the home row still count; they were used all the same.
            val apps = withTimeoutOrNull(CATALOG_WAIT_MILLIS) { appsForSettings.first { it.isNotEmpty() } } ?: appsForSettings.value
            val candidates = apps.filter { it.folderId == null }.associateBy { it.packageName }
            val tasks = withContext(Dispatchers.IO) { recentApps.recent() }
            // Closed again while the list was loading.
            if (_switcher.value == null) return@launch
            _switcher.value = if (tasks == null) {
                SwitcherState.NeedsAdb
            } else {
                SwitcherState.Ready(tasks.mapNotNull { task -> candidates[task.packageName]?.let { RecentApp(it, task) } }.take(SWITCHER_LIMIT))
            }
        }
    }

    /** Quits every app in the switcher except those the user keeps out of cleanups. */
    fun closeAllRecentApps() {
        val state = _switcher.value as? SwitcherState.Ready ?: return
        val kept = settings.value.memoryCleanExclusions
        val targets = state.apps.filter { it.app.packageName !in kept }
        _switcher.value = SwitcherState.Ready(state.apps - targets.toSet())
        viewModelScope.launch(Dispatchers.IO) { targets.forEach { recentApps.close(it.task) } }
    }

    fun dismissSwitcher() {
        _switcher.value = null
    }

    /** Quits an app from the switcher; it leaves the list at once rather than after the shell call. */
    fun closeRecentApp(item: RecentApp) {
        val state = _switcher.value as? SwitcherState.Ready ?: return
        _switcher.value = SwitcherState.Ready(state.apps - item)
        viewModelScope.launch(Dispatchers.IO) { recentApps.close(item.task) }
    }

    private val _adbSetup = MutableStateFlow<AdbSetupState>(if (localAdb.isSetUp()) AdbSetupState.Ready else AdbSetupState.Idle)
    val adbSetup: StateFlow<AdbSetupState> = _adbSetup.asStateFlow()

    fun runAdbSetup() {
        if (_adbSetup.value == AdbSetupState.Connecting) return
        _adbSetup.value = AdbSetupState.Connecting
        viewModelScope.launch {
            val result = localAdb.setUp()
            if (result == LocalAdb.SetupResult.DONE) {
                HomeKeyWatchdog.schedule(getApplication())
                homeKeyGuard.repairIfNeeded()
            }
            _adbSetup.value = when (result) {
                LocalAdb.SetupResult.DONE -> AdbSetupState.Ready
                else -> AdbSetupState.Failed(result)
            }
        }
    }

    // A foreground service, so the receiver outlives this screen: phones can only find the TV while it runs.
    private suspend fun runAirPlayReceiver() {
        settings.map { it.airplayReceiver }.distinctUntilChanged().collect { enabled ->
            AirPlayService.setRunning(getApplication(), enabled, AirPlayService.receiverName(getApplication()))
        }
    }

    // Polled only while the home screen is visible; nothing shows the value while another app is in front.
    private var memoryPollJob: Job? = null

    // Re-armed only after usage falls clearly below the threshold, so hovering around it doesn't repeat the notice.
    private var memoryAlertArmed = true

    private fun updateMemory(snapshot: MemorySnapshot) {
        val threshold = settings.value.memoryThresholdPercent
        _memory.value = snapshot
        when {
            snapshot.usedPercent >= threshold && memoryAlertArmed -> {
                memoryAlertArmed = false
                val now = System.currentTimeMillis()
                localNotices.value = localNotices.value.filterNot { it is Notice.MemoryHigh } +
                    Notice.MemoryHigh(id = "memory@$now", time = now, percent = snapshot.usedPercent, threshold = threshold)
            }
            snapshot.usedPercent < threshold - MEMORY_ALERT_REARM_PERCENT -> memoryAlertArmed = true
        }
    }

    private suspend fun watchForNewDevices() {
        // Every (port, device name) seen this session. A device whose CEC entry drops while it sleeps and returns on
        // wake is the same device, so it is announced once, not on every power cycle.
        var announced: Set<Pair<String, String>>? = null
        // Raw CEC names, so toggling "auto-detect" in settings doesn't look like devices arriving.
        rawInputs.collect { raw ->
            if (raw.isEmpty() && announced == null) return@collect
            val present = raw.mapNotNull { input -> input.cecDeviceName?.takeIf { input.connected }?.let { input.id to it } }.toSet()
            val previous = announced
            if (previous != null) {
                // Resolved from this emission, not inputs.value, which still holds the previous list at this point.
                val resolved = InputCatalog.resolve(raw, settings.value).associateBy { it.id }
                (present - previous).forEach { (inputId, name) ->
                    val input = resolved[inputId] ?: return@forEach
                    val now = System.currentTimeMillis()
                    localNotices.value = (localNotices.value + Notice.NewDevice(
                        id = "device:$inputId@$now",
                        time = now,
                        inputId = inputId,
                        deviceName = name,
                        portLabel = input.portLabel,
                        logo = input.logo,
                    )).takeLast(MAX_LOCAL_NOTICES)
                }
            }
            announced = previous.orEmpty() + present
        }
    }

    fun markNoticesSeen() {
        seenNotices.value = seenNotices.value + notices.value.map { it.id }
    }

    fun clearNotices() {
        dismissedNotices.value = dismissedNotices.value + notices.value.map { it.id }
        localNotices.value = emptyList()
    }

    /** Whether this build updates itself; the Play build is updated by Play. */
    val canSelfUpdate = SelfUpdater.SUPPORTED
    val selfUpdate: StateFlow<SelfUpdate?> = SelfUpdater.update

    private val _updateCheck = MutableStateFlow(UpdateCheck.IDLE)
    val updateCheck: StateFlow<UpdateCheck> = _updateCheck.asStateFlow()

    /** The Updates row in Settings: installs an update already found, or asks GitHub right away. */
    fun onUpdatesRow() {
        SelfUpdater.update.value?.let {
            openNotice(Notice.AppUpdate(it))
            return
        }
        if (_updateCheck.value == UpdateCheck.CHECKING) return
        _updateCheck.value = UpdateCheck.CHECKING
        viewModelScope.launch {
            val reached = SelfUpdater.checkNow(getApplication())
            _updateCheck.value = when {
                !reached -> UpdateCheck.FAILED
                SelfUpdater.update.value != null -> UpdateCheck.IDLE
                else -> UpdateCheck.UP_TO_DATE
            }
        }
    }

    fun openNotice(notice: Notice) {
        when (notice) {
            is Notice.PlayUpdate -> {
                val sent = notice.update.openIntent?.let { intent ->
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            // From Android 14 a PendingIntent no longer inherits our right to start activities.
                            val options = ActivityOptions.makeBasic()
                                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                            intent.send(getApplication(), 0, null, null, null, null, options.toBundle())
                        } else {
                            intent.send()
                        }
                        true
                    } catch (e: PendingIntent.CanceledException) {
                        false
                    }
                } ?: false
                if (!sent) openPlayStore()
            }
            is Notice.NewDevice -> inputs.value.firstOrNull { it.id == notice.inputId }?.let(::openInput)
            is Notice.MemoryHigh -> cleanMemory()
            is Notice.PhoneMessage -> Unit
            is Notice.AppUpdate -> {
                // Kept in the list, so its progress and any failure stay visible.
                viewModelScope.launch {
                    SelfUpdater.install(getApplication())
                    // With Automatic ADB the permission is given on the spot; only without it does the user need the page.
                    if (SelfUpdater.update.value?.stage == SelfUpdate.Stage.NEEDS_PERMISSION) openInstallPermissionSettings()
                }
                return
            }
        }
        dismissedNotices.value = dismissedNotices.value + notice.id
    }

    /**
     * Play's "Manage apps & games" page, where pending updates are listed. Play tells other apps nothing about pending
     * updates unless it posts a notification, so the panel links here instead of counting them.
     */
    fun openPlayUpdates() {
        val intent = Intent(PLAY_MY_DOWNLOADS)
            .setPackage(TvNotificationListener.PLAY_STORE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!startSafely(intent)) openPlayStore()
    }

    /** Android's "install unknown apps" page for Matinee; TVs without it fall back to their main settings. */
    private fun openInstallPermissionSettings() {
        val app = getApplication<Application>()
        val page = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", app.packageName, null))
        if (!startSafely(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) openSystemSettings(Settings.ACTION_SETTINGS)
    }

    private fun openPlayStore(): Boolean {
        val pm = getApplication<Application>().packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(TvNotificationListener.PLAY_STORE)
            ?: pm.getLaunchIntentForPackage(TvNotificationListener.PLAY_STORE)
            ?: return false
        return startSafely(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Role holder only: a system launcher with a higher HOME filter priority can still win the Home key. */
    fun isDefaultHome(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val roles = getApplication<Application>().getSystemService(RoleManager::class.java) ?: return false
        return roles.isRoleAvailable(RoleManager.ROLE_HOME) && roles.isRoleHeld(RoleManager.ROLE_HOME)
    }

    /** Whether the Home key opens Sahne; the Home role alone doesn't guarantee it on TVs whose stock launcher has a higher filter priority. */
    fun isHomeKeyTarget(): Boolean {
        val app = getApplication<Application>()
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return app.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == app.packageName
    }

    /** Null when the TV has no Home role; callers fall back to the Home settings screen. */
    fun defaultHomeRequestIntent(): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val roles = getApplication<Application>().getSystemService(RoleManager::class.java) ?: return null
        return if (roles.isRoleAvailable(RoleManager.ROLE_HOME)) roles.createRequestRoleIntent(RoleManager.ROLE_HOME) else null
    }

    /**
     * Android 13+ blocks accessibility permissions for apps installed from a local or downloaded APK ("restricted
     * settings"); on TVs the switch just turns itself back off. Play and adb installs are not affected.
     */
    fun isAccessibilityRestricted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val app = getApplication<Application>()
        val source = runCatching { app.packageManager.getInstallSourceInfo(app.packageName).packageSource }.getOrNull()
        return source == PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE || source == PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE
    }

    fun isHomeKeyServiceEnabled(): Boolean = homeKeyGuard.isEnabled()

    /** Whether the home screen should offer the Home button once: read from storage, not the not-yet-loaded default. */
    suspend fun shouldOfferHomeKey(): Boolean {
        if (settingsStore.settings.first().homeKeyIntroSeen) return false
        if (!homeKeyGuard.isEnabled()) return true
        // Already on (turned on in the TV's settings): nothing to offer, ever.
        settingsStore.setHomeKeyIntroSeen()
        return false
    }

    fun markHomeKeyIntroSeen() = update { setHomeKeyIntroSeen() }

    /**
     * Whether Android has the Home button service running. It can be switched on and still stopped: Android doesn't
     * restart an accessibility service whose process died until it is switched off and on again.
     */
    fun isHomeKeyServiceRunning(): Boolean = homeKeyGuard.isRunning()

    /** The home screen told the user the Home button stopped and they closed it; it isn't repeated this session. */
    var homeKeyStoppedPromptDismissed = false

    /** What keeps the Home button from opening Matinee after the user turned it on, or null when nothing does. */
    fun homeKeyProblem(): HomeKeyProblem? = homeKeyGuard.problem()

    /** The user doesn't want the Home button back; stop asking until it runs again. */
    fun forgetHomeKey() = homeKeyGuard.forget()

    /** With Automatic ADB set up, Matinee switches the Home button service itself instead of sending the user away. */
    fun canSwitchHomeKey(): Boolean = homeKeyGuard.canSwitch()

    /** Turns the Home button service on (or restarts a stopped one); false when only the TV's settings can. */
    suspend fun switchHomeKeyOn(): Boolean = homeKeyGuard.switchOn()

    fun switchHomeKeyOff(): Boolean = homeKeyGuard.switchOff()

    fun hasNotificationAccess(): Boolean {
        val app = getApplication<Application>()
        return NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName)
    }

    private val _notificationAccess = MutableStateFlow(hasNotificationAccess())

    /** Rechecked each time the home screen comes back, since access is granted in the TV's own settings. */
    val notificationAccess: StateFlow<Boolean> = _notificationAccess.asStateFlow()

    /**
     * Turns notification access on directly once Automatic ADB has granted the right to change secure settings, which
     * also works on TVs without the settings screen for it; otherwise opens that screen.
     */
    fun requestNotificationAccess() {
        if (!grantNotificationAccess()) openSystemSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        _notificationAccess.value = hasNotificationAccess()
    }

    private fun grantNotificationAccess(): Boolean {
        if (!localAdb.isSetUp()) return false
        val resolver = getApplication<Application>().contentResolver
        val listener = ComponentName(getApplication(), TvNotificationListener::class.java).flattenToString()
        return try {
            val enabled = Settings.Secure.getString(resolver, ENABLED_NOTIFICATION_LISTENERS).orEmpty().split(':').filter { it.isNotBlank() }
            if (enabled.any { it.equals(listener, ignoreCase = true) }) return true
            // Android watches this setting and binds the listener as soon as it changes.
            Settings.Secure.putString(resolver, ENABLED_NOTIFICATION_LISTENERS, (enabled + listener).joinToString(":"))
        } catch (e: SecurityException) {
            Log.w(TAG, "cannot grant notification access: ${e.message}")
            false
        } catch (e: IllegalArgumentException) {
            // Some Android versions don't let apps read this setting.
            Log.w(TAG, "cannot read notification access: ${e.message}")
            false
        }
    }

    /** How many of the things Matinee needs to work fully are missing: the Home button opening it, and notification access. */
    fun missingSetupCount(): Int {
        val homeWorks = isHomeKeyTarget() || homeKeyGuard.isRunning()
        // Watch Next only counts where the TV offers it and Continue watching is on.
        val watchNextReady = !watchNext.isOffered() || !settings.value.showLastPlayed || watchNext.hasAccess()
        return listOf(homeWorks, hasNotificationAccess(), watchNextReady).count { !it }
    }

    /** Null when the TV doesn't tell apps which screensaver is chosen. */
    fun isMatineeScreensaver(): Boolean? = screensaver.isMatinee()

    /** Makes Matinee the screensaver directly when Automatic ADB allows it, or opens the TV's screensaver settings. */
    fun chooseMatineeScreensaver(): Boolean = screensaver.setMatinee() || openSystemSettings(Settings.ACTION_DREAM_SETTINGS)

    /** Goes back to the screensaver the TV had before Matinee, directly when Automatic ADB allows it. */
    fun restoreTvScreensaver(): Boolean = screensaver.restorePrevious() || openSystemSettings(Settings.ACTION_DREAM_SETTINGS)

    private suspend fun runWeatherLoop() {
        combine(
            settings.map { Triple(it.weatherLocation, it.temperatureUnit, it.weatherRefreshMinutes) }.distinctUntilChanged(),
            weatherRefreshRequest,
        ) { config, _ -> config }.collectLatest { (location, unit, refreshMinutes) ->
            while (true) {
                val succeeded = try {
                    _weather.value = WeatherUiState.Ready(weatherClient.current(location, unit))
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    if (_weather.value !is WeatherUiState.Ready) _weather.value = WeatherUiState.Unavailable
                    false
                }
                // The launcher starts before the network after a reboot, so a failed fetch retries soon, not after the full interval.
                delay(if (succeeded) refreshMinutes * 60_000L else WEATHER_RETRY_MILLIS)
            }
        }
    }

    /** Android 12+ may refuse a foreground service started from the background; now Matinee is in front it is allowed. */
    private fun restartRefusedServices() {
        val s = settings.value
        if (s.airplayReceiver && AirPlayService.refused) {
            AirPlayService.setRunning(getApplication(), true, AirPlayService.receiverName(getApplication()))
        }
        if (s.phoneNotifications && PhoneNotificationService.refused) PhoneNotificationService.setRunning(getApplication(), true)
    }

    fun onHomeResumed() {
        receiverRefresh.value++
        _notificationAccess.value = hasNotificationAccess()
        watchNext.onAccessChanged()
        // With Automatic ADB set up, a stopped or switched-off Home button is turned back on without asking.
        viewModelScope.launch { homeKeyGuard.repairIfNeeded() }
        viewModelScope.launch { SelfUpdater.checkIfDue(getApplication()) }
        restartRefusedServices()
        memoryPollJob?.cancel()
        memoryPollJob = viewModelScope.launch {
            updateMemory(freshMemory())
            val s = settings.value
            if (s.autoCleanMemory && _memory.value.usedPercent >= s.memoryThresholdPercent) cleanMemory()
            while (isActive) {
                delay(MEMORY_POLL_MILLIS)
                updateMemory(freshMemory())
            }
        }
        viewModelScope.launch {
            _avatar.value = profilePhoto.load()
            profilePhoto.consumePendingName()?.let { settingsStore.setProfileName(it) }
        }
    }

    /**
     * The memory reading is a call into the system, which can stall on a busy TV; on the main thread while the home
     * screen comes back, that stall showed up in Android vitals as the Home key not answering.
     */
    private suspend fun freshMemory(): MemorySnapshot = withContext(Dispatchers.IO) { memoryStatus.snapshot() }

    fun onHomePaused() {
        memoryPollJob?.cancel()
        memoryPollJob = null
    }

    fun cleanMemory() {
        if (_cleaning.value) return
        _cleaning.value = true
        viewModelScope.launch {
            try {
                val candidates = allApps.value.map { it.packageName }
                val forceStop = if (localAdb.isSetUp()) backgroundApps::stopRunning else null
                _lastClean.value = memoryStatus.clean(candidates, settings.value.memoryCleanExclusions, forceStop)
                _memory.value = freshMemory()
            } finally {
                _cleaning.value = false
            }
        }
    }

    fun refreshWeather() {
        _weather.value = WeatherUiState.Loading
        weatherRefreshRequest.value++
    }

    fun searchCities(query: String) {
        citySearchJob?.cancel()
        if (query.trim().length < 2) {
            _citySearch.value = CitySearchState.Idle
            return
        }
        citySearchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MILLIS)
            _citySearch.value = CitySearchState.Searching
            _citySearch.value = try {
                CitySearchState.Results(weatherClient.searchCities(query, Locale.getDefault().language))
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                CitySearchState.Failed
            }
        }
    }

    fun clearCitySearch() {
        citySearchJob?.cancel()
        _citySearch.value = CitySearchState.Idle
    }

    /** A folder opens its contents; a locked app asks for the PIN first. [options] carries the open animation. */
    fun launchApp(app: LaunchableApp, options: Bundle? = null) {
        if (app.folderId != null) {
            _openFolder.value = app.folderId
        } else {
            gate.requireForApp(R.string.pin_reason_app, app.isLocked) { startSafely(appCatalog.launchIntent(app), options) }
        }
    }

    fun openInput(input: HdmiInput) = switchTo(inputCatalog.launchIntent(input.id))

    /** Switching can wait on adb when the TV can't open the input itself, so it never runs on the main thread. */
    private fun switchTo(intent: Intent) {
        viewModelScope.launch(Dispatchers.IO) { inputSwitcher.open(intent) }
    }

    fun openAppInfo(app: LaunchableApp) = startSafely(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    /** Opens a specific system settings screen, falling back to the main TV settings when the TV lacks that screen. */
    fun openSystemSettings(action: String): Boolean =
        startSettingsScreen(action) || startSettingsScreen(Settings.ACTION_SETTINGS)

    /**
     * Starts the screen explicitly. When a TV's settings app lacks a screen, Android TV hands the action to a stub
     * that only shows "No app can perform this action" (seen on TCL for accessibility), so the fallback would never
     * run; the stub and screens closed to other apps are skipped. Matches come ordered by priority.
     */
    private fun startSettingsScreen(action: String): Boolean {
        val app = getApplication<Application>()
        val target = app.packageManager.queryIntentActivities(Intent(action), PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo }
            .firstOrNull {
                it.packageName != SETTINGS_STUBS_PACKAGE && it.exported &&
                    (it.permission == null || app.checkSelfPermission(it.permission) == PackageManager.PERMISSION_GRANTED)
            }
            ?: return false
        return startSafely(
            Intent(action).setClassName(target.packageName, target.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    val versionName: String = runCatching {
        application.packageManager.getPackageInfo(application.packageName, 0).versionName
    }.getOrNull().orEmpty()

    private fun startSafely(intent: Intent, options: Bundle? = null): Boolean = try {
        getApplication<Application>().startActivity(intent, options)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }

    fun update(block: suspend SettingsStore.() -> Unit) {
        viewModelScope.launch { settingsStore.block() }
    }

    fun setWeatherLocation(location: WeatherLocation) {
        update { setWeatherLocation(location) }
        clearCitySearch()
    }

    fun cycleTemperatureUnit() = update {
        val current = settings.first().temperatureUnit
        setTemperatureUnit(if (current == TemperatureUnit.CELSIUS) TemperatureUnit.FAHRENHEIT else TemperatureUnit.CELSIUS)
    }

    fun setInputOverride(input: HdmiInput, name: String?, logo: DeviceLogo?) = update {
        val defaultName = input.detectedName ?: input.portLabel
        val defaultLogo = input.detectedLogo ?: DeviceLogo.OTHER
        setInputOverride(
            inputId = input.id,
            name = name?.takeIf { it.isNotBlank() && it.trim() != defaultName },
            logo = logo?.takeIf { it != defaultLogo },
        )
    }

    fun resetInputOverride(input: HdmiInput) = update { setInputOverride(input.id, null, null) }

    private val orderLock = Mutex()

    /**
     * Moves among the cards the user can see; hidden apps keep their relative order after them.
     * Serialized so quick repeated presses each start from the previous move's saved order.
     */
    fun moveApp(packageName: String, delta: Int) = update {
        orderLock.withLock {
            val current = settings.first()
            // On the grid, cards in rows of their own move within their row and the main grid moves among the rest;
            // the row layout has no custom rows and shows every card in one list.
            val rowed = if (current.homeLayout == HomeLayout.GRID) current.rows.flatMap { it.apps }.toSet() else emptySet()
            val visible = AppCatalog.ordered(allApps.value, current).map { it.packageName }.filter { it !in rowed }.toMutableList()
            val from = visible.indexOf(packageName)
            // Checked before coerceIn, which throws on the empty range an empty list gives.
            if (from < 0) return@withLock
            val to = (from + delta).coerceIn(0, visible.lastIndex)
            if (from == to) return@withLock
            visible.add(to, visible.removeAt(from))
            val rest = AppCatalog.orderedIncludingHidden(allApps.value, current).map { it.packageName }.filter { it !in visible }
            setAppOrder(visible + rest)
        }
    }

    fun toggleHidden(packageName: String) = update {
        val current = settings.first()
        val app = allApps.value.firstOrNull { it.packageName == packageName } ?: return@update
        if (AppCatalog.isHidden(app, current)) {
            setAppVisibility(hidden = current.hiddenApps - packageName, shown = current.shownApps + packageName)
        } else {
            setAppVisibility(hidden = current.hiddenApps + packageName, shown = current.shownApps - packageName)
        }
    }

    private val customizeLock = Mutex()

    private fun changeOverride(packageName: String, change: (AppOverride) -> AppOverride) = update {
        customizeLock.withLock {
            val current = settings.first().appOverrides
            val next = change(current[packageName] ?: AppOverride())
            setAppOverrides(if (next.isDefault) current - packageName else current + (packageName to next))
        }
    }

    /** A blank name goes back to the app's own name. */
    fun renameApp(packageName: String, name: String) {
        val app = allApps.value.firstOrNull { it.packageName == packageName } ?: return
        if (app.folderId != null) renameFolder(app.folderId, name) else changeOverride(packageName) { it.copy(label = name.trim().ifEmpty { null }) }
    }

    fun setAppLocked(packageName: String, locked: Boolean) = changeOverride(packageName) { it.copy(locked = locked) }

    /** Stores a picture the user chose as the app's card, replacing any earlier one. */
    fun setAppIcon(packageName: String, picture: java.io.File?) = update {
        customizeLock.withLock {
            val current = settings.first().appOverrides
            val previous = current[packageName]?.icon
            val name = picture?.let { "icon_${packageName.hashCode().toUInt()}_${System.currentTimeMillis()}.img" }
            if (picture != null && name != null) picture.renameTo(userImages.file(name))
            if (previous != null) userImages.delete(previous)
            val next = (current[packageName] ?: AppOverride()).copy(icon = name)
            setAppOverrides(if (next.isDefault) current - packageName else current + (packageName to next))
        }
    }

    /** Takes a picture the user picked in the gallery and makes it the app's card. */
    fun importAppIcon(packageName: String, image: PickedImage) {
        viewModelScope.launch {
            val incoming = userImages.file("incoming_${System.currentTimeMillis()}.img")
            // PNG keeps the transparent corners of a logo; a photo shrinks to a card-sized picture.
            if (imageImport.importTo(image, incoming, ICON_MAX_SIDE, keepAlpha = true)) setAppIcon(packageName, incoming)
        }
    }

    fun resetAppIcon(packageName: String) = setAppIcon(packageName, null)

    private suspend fun currentOrder(): List<String> =
        AppCatalog.orderedIncludingHidden(allApps.value, settings.first()).map { it.packageName }

    /** Puts a card into a row of its own, taking it out of any other row first. */
    fun addToRow(rowId: String, key: String) = update {
        customizeLock.withLock {
            val rows = settings.first().rows.map { it.copy(apps = it.apps - key) }
            setRows(rows.map { if (it.id == rowId) it.copy(apps = it.apps + key) else it })
        }
    }

    fun createRow(name: String, key: String) = update {
        customizeLock.withLock {
            val rows = settings.first().rows.map { it.copy(apps = it.apps - key) }
            setRows(rows + AppRow(AppRow.newId(), name.trim(), listOf(key)))
        }
    }

    fun removeFromRow(key: String) = update {
        customizeLock.withLock { setRows(settings.first().rows.map { it.copy(apps = it.apps - key) }) }
    }

    fun renameRow(rowId: String, name: String) = update {
        customizeLock.withLock { setRows(settings.first().rows.map { if (it.id == rowId) it.copy(name = name.trim()) else it }) }
    }

    /** Moves a whole row up (negative) or down (positive) among the rows. */
    fun moveRow(rowId: String, delta: Int) = update {
        customizeLock.withLock {
            val rows = settings.first().rows.toMutableList()
            val from = rows.indexOfFirst { it.id == rowId }
            if (from < 0) return@withLock
            val to = (from + delta).coerceIn(0, rows.lastIndex)
            if (from != to) {
                rows.add(to, rows.removeAt(from))
                setRows(rows)
            }
        }
    }

    /** The row goes away; its apps return to the main grid. */
    fun deleteRow(rowId: String) = update {
        customizeLock.withLock { setRows(settings.first().rows.filterNot { it.id == rowId }) }
    }

    /** Moves a card among the cards of its row that are on screen; ones not shown keep their place after them. */
    fun moveInRow(rowId: String, key: String, delta: Int) = update {
        customizeLock.withLock {
            val rows = settings.first().rows
            val row = rows.firstOrNull { it.id == rowId } ?: return@withLock
            val shown = apps.value.map { it.packageName }.toSet()
            val visible = row.apps.filter { it in shown }.toMutableList()
            val from = visible.indexOf(key)
            if (from < 0) return@withLock
            val to = (from + delta).coerceIn(0, visible.lastIndex)
            if (from == to) return@withLock
            visible.add(to, visible.removeAt(from))
            val updated = row.copy(apps = visible + row.apps.filter { it !in shown })
            setRows(rows.map { if (it.id == rowId) updated else it })
        }
    }

    fun createFolder(packageName: String, name: String) = update {
        customizeLock.withLock {
            val current = settings.first()
            val result = FolderEdits.create(currentOrder(), current.folders, packageName, name)
            setFolders(result.folders)
            setAppOrder(result.order)
        }
    }

    fun addToFolder(folderId: String, packageName: String) = update {
        customizeLock.withLock {
            val result = FolderEdits.add(currentOrder(), settings.first().folders, folderId, packageName)
            setFolders(result.folders)
            setAppOrder(result.order)
        }
    }

    fun removeFromFolder(packageName: String) = update {
        customizeLock.withLock {
            val result = FolderEdits.remove(currentOrder(), settings.first().folders, packageName)
            setFolders(result.folders)
            setAppOrder(result.order)
            // The folder may have just emptied; its open view would have nothing left to show.
            if (result.folders.none { it.id == _openFolder.value }) _openFolder.value = null
        }
    }

    fun deleteFolder(folderId: String) = update {
        customizeLock.withLock {
            val result = FolderEdits.delete(currentOrder(), settings.first().folders, folderId)
            setFolders(result.folders)
            setAppOrder(result.order)
            if (_openFolder.value == folderId) _openFolder.value = null
        }
    }

    fun renameFolder(folderId: String, name: String) = update {
        customizeLock.withLock { setFolders(FolderEdits.rename(settings.first().folders, folderId, name)) }
    }

    fun setPin(pin: String, kind: PinKind) {
        viewModelScope.launch { gate.setPin(pin, kind) }
    }

    fun removePin() {
        viewModelScope.launch { gate.removePin() }
    }

    fun toggleCleanExclusion(packageName: String) = update {
        val excluded = settings.first().memoryCleanExclusions
        setMemoryCleanExclusions(if (packageName in excluded) excluded - packageName else excluded + packageName)
    }

    private companion object {
        const val TAG = "LauncherViewModel"
        // Not in the public SDK; the setting Android's notification access screen writes.
        const val ENABLED_NOTIFICATION_LISTENERS = "enabled_notification_listeners"
        const val CLOSE_SETTLE_MILLIS = 600L
        const val SWITCHER_LIMIT = 12
        const val CONTINUE_LIMIT = 12
        const val CATALOG_WAIT_MILLIS = 3_000L
        // Play's own action for its "Manage apps & games" page; checked on Play Store for Google TV (Android 14).
        const val PLAY_MY_DOWNLOADS = "com.google.android.finsky.VIEW_MY_DOWNLOADS"
        const val MEMORY_POLL_MILLIS = 15_000L
        const val SEARCH_DEBOUNCE_MILLIS = 400L
        const val SPEED_CACHE_MILLIS = 5 * 60_000L
        const val ARTWORK_CACHE_BYTES = 6 * 1024 * 1024
        const val ICON_MAX_SIDE = 640
        const val WALLPAPER_MAX_SIDE = 2560
        const val WEATHER_RETRY_MILLIS = 60_000L
        const val MEMORY_ALERT_REARM_PERCENT = 5
        const val MAX_LOCAL_NOTICES = 20
        // Android TV's placeholder for settings screens a TV doesn't have.
        const val SETTINGS_STUBS_PACKAGE = "com.android.tv.frameworkpackagestubs"
    }
}
