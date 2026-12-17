package com.sureshkumar.PrintDemo.ui.activities;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.PorterDuff;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import com.sureshkumar.PrintDemo.Constants;
import com.sureshkumar.PrintDemo.ObservableSingleton;
import com.sureshkumar.PrintDemo.R;
import com.sureshkumar.PrintDemo.Util;
import com.sureshkumar.PrintDemo.observers.Observable;
import com.sureshkumar.PrintDemo.observers.Observer;
import com.sureshkumar.PrintDemo.services.AppSettings;
import com.sureshkumar.PrintDemo.services.CanonG1010RasterEncoder;
import com.sureshkumar.PrintDemo.services.FileDownloader;
import com.sureshkumar.PrintDemo.services.IdCardComposer;
import com.sureshkumar.PrintDemo.services.LanPrinterScanner;
import com.sureshkumar.PrintDemo.services.PrintCompleteService;
import com.sureshkumar.PrintDemo.services.PrintJob;
import com.sureshkumar.PrintDemo.services.PrintJobManager;
import com.sureshkumar.PrintDemo.services.PrintOptions;
import com.sureshkumar.PrintDemo.services.PrintUtility;
import com.sureshkumar.PrintDemo.services.PrinterConfig;
import com.sureshkumar.PrintDemo.services.PrinterProfile;
import com.sureshkumar.PrintDemo.services.VpnHelper;
import com.sureshkumar.PrintDemo.kotlin.PrinterUiController;
import com.sureshkumar.PrintDemo.services.WifiScanner;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * PrinterOne main activity (v2.1):
 * - Non-blocking background print spooler & queue (PrintJobManager + PrintSpoolerService)
 * - Direct Share-to-Print support (PDF, single/multi images, plain text, PRN)
 * - Android System PrintService integration (PrinterOnePrintService)
 * - Large PDF ARGB_8888 rasterization with page range, reverse order, dithering & brightness
 * - Concurrent LAN IP + Bonjour/mDNS discovery
 */
public class MyActivity extends Activity implements Observer, PrintCompleteService, PrintJobManager.QueueListener {

    private static final int REQUEST_CODE_PICK_DOCUMENT = 2001;
    private static final int REQUEST_CODE_PICK_PHOTO = 2002;
    private static final int REQUEST_CODE_POST_NOTIFICATIONS = 2003;
    private static final int REQUEST_CODE_CCCD_FRONT = 2004;
    private static final int REQUEST_CODE_CCCD_BACK = 2005;

    private static final int COLOR_ACTIVE = 0xFF1A73E8;
    private static final int COLOR_INACTIVE = 0xFF64748B;

    // Header & Root
    private View mRootContainer, mBottomNavBar;
    private View mHeaderBanner, mViewStatusDot;
    private TextView mTvHeaderPrinterName, mTvHeaderStatus, mTvHeaderSubtitle, mTvHeaderWifi;

    // Tabs
    private View mTabHome, mTabPrinters, mTabSettings;
    private View mNavHome, mNavPrinters, mNavSettings;
    private ImageView mIvNavHome, mIvNavPrinters, mIvNavSettings;
    private TextView mTvNavHome, mTvNavPrinters, mTvNavSettings;

    // Home
    private View mCardDocumentPrint, mCardPhotoPrint, mCardQuickNote, mCardTestPage, mCardFindLan, mCardPrintSettings;
    private Button mBtnIdCardPrint;
    private View mCardJobStatus;
    private TextView mTvStatus, mBtnCancelActiveJob, mBtnViewQueue;
    private ProgressBar mPbPrintProgress;

    // Printers tab
    private TextView mTvScanSubtitle;
    private Button mBtnScanLan, mBtnAddHpPrinter, mBtnTestConnection, mBtnSavePrinter;
    private ProgressBar mPbLanScan;
    private LinearLayout mContainerDiscoveredPrinters, mContainerSavedPrinters;
    private EditText mEtPrinterName, mEtRouterIp, mEtVpnIp, mEtVpnPort, mEtPort, mEtQueueName;
    private CheckBox mCbRemoteEnabled;
    private static final String[] ALL_FORM_DRIVER_MODES = new String[]{
            "AUTO",
            PrinterConfig.MODE_CANON_G1010_BW,
            PrinterConfig.MODE_CANON_G1010_COLOR,
            PrinterConfig.MODE_HP_PDF_DIRECT,
            PrinterConfig.MODE_HP_PDF_COLOR,
            PrinterConfig.MODE_PCL5,
            PrinterConfig.MODE_POSTSCRIPT,
            PrinterConfig.MODE_BROTHER_BRLASER,
            PrinterConfig.MODE_EPSON_ESCP24,
            PrinterConfig.MODE_PWG_RASTER,
            PrinterConfig.MODE_PCL3,
            PrinterConfig.MODE_THERMAL_TSPL,
            PrinterConfig.MODE_THERMAL_ZPL,
            PrinterConfig.MODE_THERMAL_EPL2,
            PrinterConfig.MODE_THERMAL_CPCL,
            PrinterConfig.MODE_THERMAL_EZPL,
            PrinterConfig.MODE_THERMAL_BROTHER_QL,
            PrinterConfig.MODE_THERMAL_80MM,
            PrinterConfig.MODE_THERMAL_58MM,
            PrinterConfig.MODE_RAW_PASSTHROUGH
    };

    private Spinner mSpFormPrintMode;
    private RadioGroup mRgProtocol;
    private RadioButton mRbLpr, mRbRaw, mRbIpp;

    // Settings tab
    private RadioGroup mRgThemeMode, mRgLanguage;
    private RadioButton mRbThemeSystem, mRbThemeLight, mRbThemeDark, mRbLangVi, mRbLangEn;
    private TextView mTvAppearanceTitle, mTvThemeLabel, mTvLangLabel, mTvAboutVersion;
    private Button mBtnDownloadAndPrint, mBtnSystemPrintSettings;
    private Button mBtnCopyEndpoint, mBtnOpenWebUi, mBtnRebootEsp32, mBtnCheckGithubUpdate;
    private int mQueueFilterMode = 0; // 0=All, 1=Active, 2=Completed, 3=Failed
    private Button mBtnOpenVpnConnect, mBtnTestVpnPrinter, mBtnPadavanNgrokGuide, mBtnPadavanVpnGuide;
    private TextView mTvVpnStatus;

    // State & Services
    private PrintUtility mPrintUtility;
    private LanPrinterScanner mLanScanner;
    private Observable mObservable;
    private PrinterProfile mActivePrinter;
    private boolean mIsScanning = false;
    private String mActiveJobId = null;
    private AlertDialog mQueueDialog = null;
    private LinearLayout mQueueDialogList = null;
    private Uri mCccdFrontUri = null, mCccdBackUri = null;
    private int mCccdFrontRot = 0, mCccdBackRot = 0;
    private boolean mCccdAutoCrop = true, mCccdCutGuide = true;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);

        mObservable = ObservableSingleton.getInstance();
        WifiManager wifiManager = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        mPrintUtility = new PrintUtility(this, wifiManager, new WifiScanner());
        mLanScanner = new LanPrinterScanner();

        bindViews();
        loadActivePrinterToUi();
        setupListeners();
        applyThemeAndLanguage();
        selectTab(0);
        checkActivePrinterOnline();
        requestNotificationPermissionIfNeeded();

        PrintJobManager.getInstance().addListener(this);
        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                try {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQUEST_CODE_POST_NOTIFICATIONS);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void bindViews() {
        mRootContainer = findViewById(R.id.rootContainer);
        mBottomNavBar = findViewById(R.id.bottomNavBar);
        mHeaderBanner = findViewById(R.id.headerBanner);
        mViewStatusDot = findViewById(R.id.viewStatusDot);
        mTvHeaderPrinterName = (TextView) findViewById(R.id.tvHeaderPrinterName);
        mTvHeaderStatus = (TextView) findViewById(R.id.tvHeaderStatus);
        mTvHeaderSubtitle = (TextView) findViewById(R.id.tvHeaderSubtitle);
        mTvHeaderWifi = (TextView) findViewById(R.id.tvHeaderWifi);

        mTabHome = findViewById(R.id.tabHome);
        mTabPrinters = findViewById(R.id.tabPrinters);
        mTabSettings = findViewById(R.id.tabSettings);

        mNavHome = findViewById(R.id.navHome);
        mNavPrinters = findViewById(R.id.navPrinters);
        mNavSettings = findViewById(R.id.navSettings);
        mIvNavHome = (ImageView) findViewById(R.id.ivNavHome);
        mIvNavPrinters = (ImageView) findViewById(R.id.ivNavPrinters);
        mIvNavSettings = (ImageView) findViewById(R.id.ivNavSettings);
        mTvNavHome = (TextView) findViewById(R.id.tvNavHome);
        mTvNavPrinters = (TextView) findViewById(R.id.tvNavPrinters);
        mTvNavSettings = (TextView) findViewById(R.id.tvNavSettings);

        mCardDocumentPrint = findViewById(R.id.cardDocumentPrint);
        mCardPhotoPrint = findViewById(R.id.cardPhotoPrint);
        mCardQuickNote = findViewById(R.id.cardQuickNote);
        mCardTestPage = findViewById(R.id.cardTestPage);
        mCardFindLan = findViewById(R.id.cardFindLan);
        mCardPrintSettings = findViewById(R.id.cardPrintSettings);
        mBtnIdCardPrint = (Button) findViewById(R.id.btnIdCardPrint);

        mCardJobStatus = findViewById(R.id.cardJobStatus);
        mTvStatus = (TextView) findViewById(R.id.tvStatus);
        mBtnCancelActiveJob = (TextView) findViewById(R.id.btnCancelActiveJob);
        mBtnViewQueue = (TextView) findViewById(R.id.btnViewQueue);
        mPbPrintProgress = (ProgressBar) findViewById(R.id.pbPrintProgress);

        mTvScanSubtitle = (TextView) findViewById(R.id.tvScanSubtitle);
        mBtnScanLan = (Button) findViewById(R.id.btnScanLan);
        mBtnAddHpPrinter = (Button) findViewById(R.id.btnAddHpPrinter);
        mPbLanScan = (ProgressBar) findViewById(R.id.pbLanScan);
        mContainerDiscoveredPrinters = (LinearLayout) findViewById(R.id.containerDiscoveredPrinters);
        mContainerSavedPrinters = (LinearLayout) findViewById(R.id.containerSavedPrinters);

        mEtPrinterName = (EditText) findViewById(R.id.etPrinterName);
        mSpFormPrintMode = (Spinner) findViewById(R.id.spFormPrintMode);
        String[] driverLabels = new String[ALL_FORM_DRIVER_MODES.length];
        driverLabels[0] = "Tự động nhận diện theo tên máy in (Auto)";
        for (int i = 1; i < ALL_FORM_DRIVER_MODES.length; i++) {
            driverLabels[i] = PrinterConfig.getDriverDisplayName(ALL_FORM_DRIVER_MODES[i]);
        }
        mSpFormPrintMode.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, driverLabels));
        mEtRouterIp = (EditText) findViewById(R.id.etRouterIp);
        mEtVpnIp = (EditText) findViewById(R.id.etVpnIp);
        mEtVpnPort = (EditText) findViewById(R.id.etVpnPort);
        mCbRemoteEnabled = (CheckBox) findViewById(R.id.cbRemoteEnabled);
        mEtPort = (EditText) findViewById(R.id.etPort);
        mEtQueueName = (EditText) findViewById(R.id.etQueueName);
        mRgProtocol = (RadioGroup) findViewById(R.id.rgProtocol);
        mRbLpr = (RadioButton) findViewById(R.id.rbLpr);
        mRbRaw = (RadioButton) findViewById(R.id.rbRaw);
        mRbIpp = (RadioButton) findViewById(R.id.rbIpp);
        mBtnTestConnection = (Button) findViewById(R.id.btnTestConnection);
        mBtnSavePrinter = (Button) findViewById(R.id.btnSavePrinter);

        mRgThemeMode = (RadioGroup) findViewById(R.id.rgThemeMode);
        mRbThemeSystem = (RadioButton) findViewById(R.id.rbThemeSystem);
        mRbThemeLight = (RadioButton) findViewById(R.id.rbThemeLight);
        mRbThemeDark = (RadioButton) findViewById(R.id.rbThemeDark);
        mRgLanguage = (RadioGroup) findViewById(R.id.rgLanguage);
        mRbLangVi = (RadioButton) findViewById(R.id.rbLangVi);
        mRbLangEn = (RadioButton) findViewById(R.id.rbLangEn);
        mTvAppearanceTitle = (TextView) findViewById(R.id.tvAppearanceTitle);
        mTvThemeLabel = (TextView) findViewById(R.id.tvThemeLabel);
        mTvLangLabel = (TextView) findViewById(R.id.tvLangLabel);
        mTvAboutVersion = (TextView) findViewById(R.id.tvAboutVersion);
        if (mTvAboutVersion != null) {
            try {
                String ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                if (ver != null && !ver.trim().isEmpty()) {
                    mTvAboutVersion.setText("PrinterOne v" + ver);
                }
            } catch (Exception ignored) {}
        }
        PrinterUiController.bindEngineStatusView((TextView) findViewById(R.id.tvNativeEngineStatus));

        mTvVpnStatus = (TextView) findViewById(R.id.tvVpnStatus);
        mBtnOpenVpnConnect = (Button) findViewById(R.id.btnOpenVpnConnect);
        mBtnTestVpnPrinter = (Button) findViewById(R.id.btnTestVpnPrinter);
        mBtnPadavanNgrokGuide = (Button) findViewById(R.id.btnPadavanNgrokGuide);
        mBtnPadavanVpnGuide = (Button) findViewById(R.id.btnPadavanVpnGuide);
        mBtnCopyEndpoint = (Button) findViewById(R.id.btnCopyEndpoint);
        mBtnOpenWebUi = (Button) findViewById(R.id.btnOpenWebUi);
        mBtnRebootEsp32 = (Button) findViewById(R.id.btnRebootEsp32);
        mBtnCheckGithubUpdate = (Button) findViewById(R.id.btnCheckGithubUpdate);
        mBtnDownloadAndPrint = (Button) findViewById(R.id.btnDownloadAndPrint);
        mBtnSystemPrintSettings = (Button) findViewById(R.id.btnSystemPrintSettings);
    }

    private void loadActivePrinterToUi() {
        mActivePrinter = PrinterProfile.getActive(this);

        mTvHeaderPrinterName.setText(mActivePrinter.getName());
        mTvHeaderSubtitle.setText(mActivePrinter.getSubtitle());

        mEtPrinterName.setText(mActivePrinter.getName());
        mEtRouterIp.setText(mActivePrinter.getIp());
        mEtVpnIp.setText(mActivePrinter.getRemoteVpnIp());
        mEtVpnPort.setText(mActivePrinter.getRawRemotePort() > 0 ? String.valueOf(mActivePrinter.getRawRemotePort()) : "");
        mCbRemoteEnabled.setChecked(mActivePrinter.isRemoteEnabled());
        mEtPort.setText(String.valueOf(mActivePrinter.getPort()));
        mEtQueueName.setText(mActivePrinter.getQueueName());
        if (mActivePrinter.isIpp()) {
            mRbIpp.setChecked(true);
            mEtQueueName.setEnabled(false);
        } else if (mActivePrinter.isLpr()) {
            mRbLpr.setChecked(true);
            mEtQueueName.setEnabled(true);
        } else {
            mRbRaw.setChecked(true);
            mEtQueueName.setEnabled(false);
        }

        String mode = mActivePrinter.getPrintMode();
        int matchedIdx = 1;
        for (int i = 1; i < ALL_FORM_DRIVER_MODES.length; i++) {
            if (ALL_FORM_DRIVER_MODES[i].equalsIgnoreCase(mode)) {
                matchedIdx = i;
                break;
            }
        }
        mSpFormPrintMode.setSelection(matchedIdx);

        updateWifiSignalHeader();
        renderSavedPrintersList();
    }

    private void selectTab(int index) {
        mTabHome.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        mTabPrinters.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        mTabSettings.setVisibility(index == 2 ? View.VISIBLE : View.GONE);

        updateNavItem(mIvNavHome, mTvNavHome, index == 0);
        updateNavItem(mIvNavPrinters, mTvNavPrinters, index == 1);
        updateNavItem(mIvNavSettings, mTvNavSettings, index == 2);
        if (index == 2) {
            refreshVpnStatusUi();
        }
    }

    private void refreshVpnStatusUi() {
        if (mTvVpnStatus == null) return;
        boolean connected = VpnHelper.isVpnConnected(this);
        mTvVpnStatus.setText(VpnHelper.getVpnStatusSummary(this));
        mTvVpnStatus.setTextColor(connected ? 0xFF15803D : 0xFF64748B);
    }

    private void updateNavItem(ImageView icon, TextView label, boolean active) {
        int color = active ? COLOR_ACTIVE : COLOR_INACTIVE;
        icon.setColorFilter(color, PorterDuff.Mode.SRC_IN);
        label.setTextColor(color);
    }

    private void checkActivePrinterOnline() {
        mTvHeaderStatus.setText("Đang kiểm tra...");
        final PrinterConfig primary = mActivePrinter.toPrinterConfig();
        mPrintUtility.testRouterConnection(primary, new PrintUtility.PrintCallback() {
            @Override
            public void onStatusUpdate(int progressPercent, String message) {
            }

            @Override
            public void onSuccess(String message) {
                mActivePrinter.setOnline(true);
                mViewStatusDot.setBackgroundResource(R.drawable.dot_online);
                mTvHeaderStatus.setText("Online");
            }

            @Override
            public void onError(String errorMessage) {
                // Probe alternate port (LPR 515 <-> RAW 9100) so user knows immediately if router uses the other protocol
                final boolean tryRaw = primary.isLpr();
                final int altPort = tryRaw ? PrinterConfig.DEFAULT_RAW_PORT : PrinterConfig.DEFAULT_LPR_PORT;
                final String altProto = tryRaw ? PrinterConfig.PROTOCOL_RAW : PrinterConfig.PROTOCOL_LPR;
                PrinterConfig altCfg = new PrinterConfig(primary.getRouterIp(), altProto, altPort, primary.getLprQueue(), primary.getPrintMode());
                mPrintUtility.testRouterConnection(altCfg, new PrintUtility.PrintCallback() {
                    @Override
                    public void onStatusUpdate(int progressPercent, String message) {}

                    @Override
                    public void onSuccess(String message) {
                        mActivePrinter.setOnline(true);
                        mViewStatusDot.setBackgroundResource(R.drawable.dot_online);
                        mTvHeaderStatus.setText("Online qua " + altProto + ":" + altPort + " (Cổng " + primary.getPort() + " đóng)");
                    }

                    @Override
                    public void onError(String err2) {
                        // If LAN IP is unreachable, probe per-printer Ngrok TCP / OpenVPN according to its remoteMode
                        if (primary.hasNgrokEndpoint()) {
                            final String ngrokHost = primary.getResolvedNgrokHost();
                            final int ngrokPort = primary.getResolvedNgrokPort();
                            PrinterConfig ngrokCfg = new PrinterConfig(ngrokHost, "", 0, false, "", PrinterConfig.REMOTE_MODE_OFF,
                                    primary.getProtocol(), ngrokPort, primary.getLprQueue(), primary.getPrintMode());
                            mPrintUtility.testRouterConnection(ngrokCfg, new PrintUtility.PrintCallback() {
                                @Override public void onStatusUpdate(int progressPercent, String message) {}
                                @Override
                                public void onSuccess(String message) {
                                    mActivePrinter.setOnline(true);
                                    mViewStatusDot.setBackgroundResource(R.drawable.dot_online);
                                    mTvHeaderStatus.setText("Online qua Ngrok (" + ngrokHost + ":" + ngrokPort + ")");
                                }
                                @Override
                                public void onError(String errNgrok) {
                                    probeOpenVpnFallbackStatus(primary);
                                }
                            });
                        } else {
                            probeOpenVpnFallbackStatus(primary);
                        }
                    }
                });
            }
        });
    }

    private void probeOpenVpnFallbackStatus(final PrinterConfig primary) {
        if (primary.hasOpenVpnEndpoint()) {
            final String vpnIp = primary.getResolvedRemoteHost();
            final int vpnPort = primary.getRemotePort();
            PrinterConfig vpnCfg = new PrinterConfig(vpnIp, "", 0, false, "", PrinterConfig.REMOTE_MODE_OFF,
                    primary.getProtocol(), vpnPort, primary.getLprQueue(), primary.getPrintMode());
            mPrintUtility.testRouterConnection(vpnCfg, new PrintUtility.PrintCallback() {
                @Override public void onStatusUpdate(int progressPercent, String message) {}
                @Override
                public void onSuccess(String message) {
                    mActivePrinter.setOnline(true);
                    mViewStatusDot.setBackgroundResource(R.drawable.dot_online);
                    mTvHeaderStatus.setText("Online qua OpenVPN (" + vpnIp + ":" + vpnPort + ")");
                }
                @Override
                public void onError(String errVpn) {
                    mActivePrinter.setOnline(false);
                    mViewStatusDot.setBackgroundResource(R.drawable.dot_offline);
                    mTvHeaderStatus.setText("Offline (Chạm thử lại / kiểm tra Ngrok hoặc VPN)");
                }
            });
        } else {
            mActivePrinter.setOnline(false);
            mViewStatusDot.setBackgroundResource(R.drawable.dot_offline);
            mTvHeaderStatus.setText("Offline (Chạm để thử lại)");
        }
    }

    private void setupListeners() {
        mHeaderBanner.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkActivePrinterOnline();
            }
        });

        // Bottom Navigation
        mNavHome.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { selectTab(0); }
        });
        mNavPrinters.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { selectTab(1); }
        });
        mNavSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { selectTab(2); }
        });

        // Home Cards
        mCardDocumentPrint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openFilePicker(REQUEST_CODE_PICK_DOCUMENT, new String[]{"application/pdf", "application/octet-stream"}, false);
            }
        });
        mCardPhotoPrint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openFilePicker(REQUEST_CODE_PICK_PHOTO, new String[]{"image/*"}, true);
            }
        });
        mCardQuickNote.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { showQuickNoteDialog(null, null); }
        });
        mCardTestPage.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PrintJobManager.getInstance().enqueueTestPage(MyActivity.this, mActivePrinter.toPrinterConfig());
                Toast.makeText(MyActivity.this, "Đã đẩy trang kiểm tra vào hàng đợi in nền", Toast.LENGTH_SHORT).show();
            }
        });
        mCardFindLan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(1);
                startLanDiscovery();
            }
        });
        mCardPrintSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { selectTab(2); }
        });
        mBtnIdCardPrint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { showIdCardComposerDialog(); }
        });

        // Live Job Status / Queue Card
        mCardJobStatus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { showPrintQueueDialog(); }
        });
        mBtnViewQueue.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { showPrintQueueDialog(); }
        });
        mBtnCancelActiveJob.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mActiveJobId != null) {
                    PrintJobManager.getInstance().cancelJob(mActiveJobId);
                    Toast.makeText(MyActivity.this, "Đang hủy lệnh in...", Toast.LENGTH_SHORT).show();
                }
            }
        });

        // Printers Tab
        mBtnScanLan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mIsScanning) {
                    mLanScanner.stopScan();
                    mIsScanning = false;
                    mBtnScanLan.setText("Quét máy in trong mạng LAN");
                    mPbLanScan.setVisibility(View.GONE);
                } else {
                    startLanDiscovery();
                }
            }
        });

        mBtnAddHpPrinter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAddHpPrinterByIpDialog();
            }
        });

        mRgProtocol.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                if (checkedId == R.id.rbIpp) {
                    mEtPort.setText(String.valueOf(PrinterConfig.DEFAULT_IPP_PORT));
                    mEtQueueName.setEnabled(false);
                } else if (checkedId == R.id.rbRaw) {
                    mEtPort.setText(String.valueOf(PrinterConfig.DEFAULT_RAW_PORT));
                    mEtQueueName.setEnabled(false);
                } else {
                    mEtPort.setText(String.valueOf(PrinterConfig.DEFAULT_LPR_PORT));
                    mEtQueueName.setEnabled(true);
                }
            }
        });

        mBtnTestConnection.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final PrinterProfile temp = buildProfileFromForm();
                Toast.makeText(MyActivity.this, "Đang kiểm tra " + temp.getIp() + ":" + temp.getPort() + "...", Toast.LENGTH_SHORT).show();
                mPrintUtility.testRouterConnection(temp.toPrinterConfig(), new PrintUtility.PrintCallback() {
                    @Override
                    public void onStatusUpdate(int progressPercent, String message) {}

                    @Override
                    public void onSuccess(String message) {
                        Toast.makeText(MyActivity.this, "Kết nối thành công! " + message, Toast.LENGTH_LONG).show();
                    }

                    @Override
                    public void onError(final String errorMessage) {
                        final boolean tryRaw = temp.isLpr();
                        final int altPort = tryRaw ? PrinterConfig.DEFAULT_RAW_PORT : PrinterConfig.DEFAULT_LPR_PORT;
                        final String altProto = tryRaw ? PrinterConfig.PROTOCOL_RAW : PrinterConfig.PROTOCOL_LPR;
                        PrinterConfig altCfg = new PrinterConfig(temp.getIp(), altProto, altPort, temp.getQueueName(), temp.getPrintMode());
                        mPrintUtility.testRouterConnection(altCfg, new PrintUtility.PrintCallback() {
                            @Override
                            public void onStatusUpdate(int progressPercent, String message) {}

                            @Override
                            public void onSuccess(String msg) {
                                new AlertDialog.Builder(MyActivity.this)
                                        .setTitle("Phát hiện cổng " + altProto + " (" + altPort + ") đang mở")
                                        .setMessage("Router " + temp.getIp() + " đang đóng cổng " + temp.getPort()
                                                + ", nhưng cổng " + altProto + " (" + altPort + ") đang hoạt động bình thường.\n\n"
                                                + "Bạn có muốn chuyển sang " + altProto + " (" + altPort + ") ngay không?")
                                        .setPositiveButton("Chuyển sang " + altProto + " (" + altPort + ")", new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(DialogInterface dialog, int which) {
                                                if (tryRaw) mRbRaw.setChecked(true);
                                                else mRbLpr.setChecked(true);
                                                mEtPort.setText(String.valueOf(altPort));
                                                PrinterProfile updated = buildProfileFromForm();
                                                PrinterProfile.upsertAndSelect(MyActivity.this, updated);
                                                loadActivePrinterToUi();
                                                checkActivePrinterOnline();
                                                Toast.makeText(MyActivity.this, "Đã chuyển sang " + altProto + ":" + altPort + "!", Toast.LENGTH_SHORT).show();
                                            }
                                        })
                                        .setNegativeButton("Để sau", null)
                                        .show();
                            }

                            @Override
                            public void onError(String err2) {
                                Toast.makeText(MyActivity.this, errorMessage, Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                });
            }
        });

        mBtnSavePrinter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PrinterProfile profile = buildProfileFromForm();
                PrinterProfile.upsertAndSelect(MyActivity.this, profile);
                loadActivePrinterToUi();
                checkActivePrinterOnline();
                Toast.makeText(MyActivity.this, "Đã chọn máy in: " + profile.getName(), Toast.LENGTH_SHORT).show();
            }
        });

        // Settings Tab — Theme & Language
        int savedTheme = AppSettings.getThemeMode(this);
        if (savedTheme == AppSettings.THEME_LIGHT) mRbThemeLight.setChecked(true);
        else if (savedTheme == AppSettings.THEME_DARK) mRbThemeDark.setChecked(true);
        else mRbThemeSystem.setChecked(true);

        if (AppSettings.isEnglish(this)) mRbLangEn.setChecked(true);
        else mRbLangVi.setChecked(true);

        mRgThemeMode.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                int mode = AppSettings.THEME_SYSTEM;
                if (checkedId == R.id.rbThemeLight) mode = AppSettings.THEME_LIGHT;
                else if (checkedId == R.id.rbThemeDark) mode = AppSettings.THEME_DARK;
                AppSettings.setThemeMode(MyActivity.this, mode);
                applyThemeAndLanguage();
            }
        });

        mRgLanguage.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                String lang = (checkedId == R.id.rbLangEn) ? AppSettings.LANG_EN : AppSettings.LANG_VI;
                AppSettings.setLanguage(MyActivity.this, lang);
                applyThemeAndLanguage();
            }
        });

        mBtnOpenVpnConnect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VpnHelper.openOpenVpnApp(MyActivity.this);
            }
        });

        mBtnTestVpnPrinter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshVpnStatusUi();
                testPerPrinterRemoteEndpoint(mActivePrinter);
            }
        });

        mBtnPadavanNgrokGuide.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new AlertDialog.Builder(MyActivity.this)
                        .setTitle("In từ xa qua Ngrok TCP (Padavan)")
                        .setMessage(VpnHelper.getPadavanNgrokSetupGuide())
                        .setNegativeButton("Đóng", null)
                        .show();
            }
        });

        mBtnPadavanVpnGuide.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new AlertDialog.Builder(MyActivity.this)
                        .setTitle("Cấu hình OpenVPN Server (Padavan)")
                        .setMessage(VpnHelper.getPadavanSetupGuide())
                        .setPositiveButton("Mở OpenVPN Connect", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                VpnHelper.openOpenVpnApp(MyActivity.this);
                            }
                        })
                        .setNegativeButton("Đóng", null)
                        .show();
            }
        });

        mBtnCopyEndpoint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String addr = mActivePrinter.isIpp()
                        ? ("http://" + mActivePrinter.getIp() + ":" + mActivePrinter.getPort() + "/ipp/print")
                        : (mActivePrinter.getIp() + ":" + mActivePrinter.getPort());
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("PrinterOne Endpoint", addr));
                    Toast.makeText(MyActivity.this, "Đã chép: " + addr, Toast.LENGTH_LONG).show();
                }
            }
        });

        mBtnOpenWebUi.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    String webUrl = "http://" + mActivePrinter.getIp() + "/";
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(webUrl)));
                } catch (Exception e) {
                    Toast.makeText(MyActivity.this, "Không mở được trình duyệt: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            }
        });

        if (mBtnRebootEsp32 != null) {
            mBtnRebootEsp32.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    final String ip = mActivePrinter.getIp();
                    new AlertDialog.Builder(MyActivity.this)
                            .setTitle("Khởi động lại ESP32 AirPrint")
                            .setMessage("Gửi lệnh POST http://" + ip + "/api/reboot tới ESP32?")
                            .setPositiveButton("Khởi động lại", new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog, int which) {
                                    rebootEsp32Server(ip);
                                }
                            })
                            .setNegativeButton("Hủy", null)
                            .show();
                }
            });
        }

        mBtnCheckGithubUpdate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkGithubLatestRelease();
            }
        });

        mBtnDownloadAndPrint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { showDownloadAndPrintDialog(); }
        });

        mBtnSystemPrintSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    Intent intent = new Intent(Settings.ACTION_PRINT_SETTINGS);
                    startActivity(intent);
                    Toast.makeText(MyActivity.this, "Hãy bật 'PrinterOne' để in từ mọi ứng dụng Android!", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(MyActivity.this, "Mở Cài đặt > Kết nối > In ấn > Bật PrinterOne", Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    // ---- Incoming Android Share / View Intent Handling ----

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        String type = intent.getType();

        if (Intent.ACTION_SEND.equals(action)) {
            Uri streamUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (streamUri != null) {
                selectTab(0);
                showSingleFilePrintOptionsDialog(streamUri, type);
            } else if ("text/plain".equals(type)) {
                String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
                String sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
                if (sharedText != null && !sharedText.trim().isEmpty()) {
                    selectTab(0);
                    showQuickNoteDialog(sharedSubject, sharedText);
                }
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (uris != null && !uris.isEmpty()) {
                selectTab(0);
                if (uris.size() == 1) {
                    showSingleFilePrintOptionsDialog(uris.get(0), type);
                } else {
                    showMultiPhotoPrintOptionsDialog(uris);
                }
            }
        } else if (Intent.ACTION_VIEW.equals(action)) {
            Uri dataUri = intent.getData();
            if (dataUri != null) {
                selectTab(0);
                showSingleFilePrintOptionsDialog(dataUri, type);
            }
        }
    }

    // ---- Pre-Print Options Dialogs (NetPrinter-inspired) ----

    private void showSingleFilePrintOptionsDialog(final Uri uri, final String hintMimeType) {
        final String displayName = PrintJobManager.resolveDisplayName(this, uri);
        String resolvedMime = getContentResolver().getType(uri);
        if (resolvedMime == null) resolvedMime = hintMimeType;
        final String mimeType = resolvedMime;
        final String ext = PrintJobManager.resolveExtension(displayName, mimeType);
        final boolean isPdf = "pdf".equalsIgnoreCase(ext)
                || (mimeType != null && mimeType.toLowerCase(Locale.US).contains("pdf"));
        final boolean isPrn = "prn".equalsIgnoreCase(ext);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40, 20, 40, 16);
        scroll.addView(root);

        // Live Preview Thumbnail Box (PDF page 1 or Image)
        final ImageView ivPreview = new ImageView(this);
        ivPreview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ivPreview.setBackgroundColor(0xFFE2E8F0);
        ivPreview.setPadding(12, 12, 12, 12);
        LinearLayout.LayoutParams lpPrev = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 380);
        lpPrev.setMargins(0, 0, 0, 12);
        ivPreview.setLayoutParams(lpPrev);
        ivPreview.setVisibility(isPrn ? View.GONE : View.VISIBLE);
        root.addView(ivPreview);

        final TextView tvFileInfo = new TextView(this);
        tvFileInfo.setText(displayName + (isPdf ? " (đang tải xem trước...)" : ""));
        tvFileInfo.setTextColor(0xFF0F172A);
        tvFileInfo.setTextSize(14f);
        tvFileInfo.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(tvFileInfo);

        // Printer Selector Dropdown
        final List<PrinterProfile> allPrinters = PrinterProfile.loadAll(this);
        String[] printerNames = new String[allPrinters.size()];
        int activeIdx = 0;
        for (int i = 0; i < allPrinters.size(); i++) {
            PrinterProfile p = allPrinters.get(i);
            printerNames[i] = p.getName() + " (" + p.getIp() + ":" + p.getPort() + ")";
            if (mActivePrinter != null && p.getId().equals(mActivePrinter.getId())) {
                activeIdx = i;
            }
        }
        root.addView(makeSectionLabel("Máy in:"));
        final Spinner spPrinter = new Spinner(this);
        spPrinter.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, printerNames));
        spPrinter.setSelection(activeIdx);
        root.addView(spPrinter);

        // Row: Copies | Paper Size
        LinearLayout rowCopiesPaper = new LinearLayout(this);
        rowCopiesPaper.setOrientation(LinearLayout.HORIZONTAL);
        rowCopiesPaper.setPadding(0, 8, 0, 0);

        LinearLayout colCopies = new LinearLayout(this);
        colCopies.setOrientation(LinearLayout.VERTICAL);
        colCopies.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        colCopies.addView(makeSectionLabel("Bản sao:"));
        final EditText etCopies = new EditText(this);
        etCopies.setInputType(InputType.TYPE_CLASS_NUMBER);
        etCopies.setText(String.valueOf(mActivePrinter.getCopies()));
        colCopies.addView(etCopies);

        LinearLayout colPaper = new LinearLayout(this);
        colPaper.setOrientation(LinearLayout.VERTICAL);
        colPaper.setPadding(16, 0, 0, 0);
        colPaper.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f));
        colPaper.addView(makeSectionLabel("Khổ giấy:"));
        final Spinner spPaper = new Spinner(this);
        spPaper.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                PrintOptions.ALL_PAPER_LABELS));
        colPaper.addView(spPaper);

        rowCopiesPaper.addView(colCopies);
        rowCopiesPaper.addView(colPaper);
        root.addView(rowCopiesPaper);

        // Row: Color Mode (only shown when selected printer supports Color!) | Orientation
        LinearLayout rowColorOrient = new LinearLayout(this);
        rowColorOrient.setOrientation(LinearLayout.HORIZONTAL);

        final LinearLayout colColor = new LinearLayout(this);
        colColor.setOrientation(LinearLayout.VERTICAL);
        colColor.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f));
        colColor.addView(makeSectionLabel("Chế độ màu:"));
        final Spinner spMode = new Spinner(this);
        spMode.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Đen trắng (Tốc độ cao)", "In màu (Color)"}));
        if (PrinterConfig.MODE_CANON_G1010_COLOR.equals(mActivePrinter.getPrintMode())
                || PrinterConfig.MODE_HP_PDF_COLOR.equals(mActivePrinter.getPrintMode())) {
            spMode.setSelection(1);
        } else {
            spMode.setSelection(0);
        }
        colColor.addView(spMode);
        colColor.setVisibility((!isPrn && mActivePrinter.supportsColor()) ? View.VISIBLE : View.GONE);

        spPrinter.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                PrinterProfile sel = allPrinters.get(Math.max(0, Math.min(allPrinters.size() - 1, position)));
                boolean showColor = !isPrn && sel.supportsColor();
                colColor.setVisibility(showColor ? View.VISIBLE : View.GONE);
                if (showColor) {
                    boolean defColor = PrinterConfig.MODE_CANON_G1010_COLOR.equals(sel.getPrintMode())
                            || PrinterConfig.MODE_HP_PDF_COLOR.equals(sel.getPrintMode());
                    spMode.setSelection(defColor ? 1 : 0);
                }
            }
            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });

        LinearLayout colOrient = new LinearLayout(this);
        colOrient.setOrientation(LinearLayout.VERTICAL);
        colOrient.setPadding(16, 0, 0, 0);
        colOrient.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        colOrient.addView(makeSectionLabel("Bố trí:"));
        final Spinner spOrient = new Spinner(this);
        spOrient.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Tự động", "Dọc", "Ngang"}));
        colOrient.addView(spOrient);

        rowColorOrient.addView(colColor);
        rowColorOrient.addView(colOrient);
        root.addView(rowColorOrient);

        // PDF Page Range & Manual Duplex
        final EditText etFromPage = new EditText(this);
        final EditText etToPage = new EditText(this);
        final Spinner spPageFilter = new Spinner(this);
        final CheckBox cbReverse = new CheckBox(this);
        if (isPdf) {
            root.addView(makeSectionLabel("Trang (để trống = tất cả):"));
            LinearLayout rowPages = new LinearLayout(this);
            rowPages.setOrientation(LinearLayout.HORIZONTAL);
            rowPages.setGravity(Gravity.CENTER_VERTICAL);

            etFromPage.setInputType(InputType.TYPE_CLASS_NUMBER);
            etFromPage.setHint("Từ (1)");
            etFromPage.setText("1");
            etFromPage.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView dash = new TextView(this);
            dash.setText("  -  ");

            etToPage.setInputType(InputType.TYPE_CLASS_NUMBER);
            etToPage.setHint("Đến trang");
            etToPage.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            rowPages.addView(etFromPage);
            rowPages.addView(dash);
            rowPages.addView(etToPage);
            root.addView(rowPages);

            root.addView(makeSectionLabel("Hai mặt thủ công (Manual Duplex):"));
            spPageFilter.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                    new String[]{
                            PrintOptions.getPageFilterName(PrintOptions.PAGE_FILTER_ALL),
                            PrintOptions.getPageFilterName(PrintOptions.PAGE_FILTER_ODD),
                            PrintOptions.getPageFilterName(PrintOptions.PAGE_FILTER_EVEN)
                    }));
            root.addView(spPageFilter);

            cbReverse.setText("In ngược thứ tự (trang cuối trước)");
            root.addView(cbReverse);
        }

        // Scaling & Dithering
        root.addView(makeSectionLabel("Tỉ lệ ảnh trong khổ giấy:"));
        final Spinner spScale = new Spinner(this);
        spScale.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{
                        PrintOptions.getScaleModeName(PrintOptions.SCALE_FIT_MARGIN),
                        PrintOptions.getScaleModeName(PrintOptions.SCALE_FIT_NO_MARGIN),
                        PrintOptions.getScaleModeName(PrintOptions.SCALE_CROP_FILL),
                        PrintOptions.getScaleModeName(PrintOptions.SCALE_BINDING_WIDE)
                }));
        root.addView(spScale);

        root.addView(makeSectionLabel("Thuật toán xử lý ảnh (Dithering):"));
        final Spinner spDither = new Spinner(this);
        spDither.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{
                        PrintOptions.getDitherName(PrintOptions.DITHER_FLOYD_STEINBERG),
                        PrintOptions.getDitherName(PrintOptions.DITHER_ORDERED_BAYER),
                        PrintOptions.getDitherName(PrintOptions.DITHER_THRESHOLD),
                        PrintOptions.getDitherName(PrintOptions.DITHER_PHOTO_JJN)
                }));
        root.addView(spDither);

        // Brightness SeekBar (-40% .. +40%)
        final TextView tvBright = makeSectionLabel("Độ sáng bản in: 0%");
        root.addView(tvBright);
        final SeekBar sbBrightness = new SeekBar(this);
        sbBrightness.setMax(80);
        sbBrightness.setProgress(40);
        sbBrightness.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int val = progress - 40;
                tvBright.setText("Độ sáng bản in: " + (val >= 0 ? "+" : "") + val + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        root.addView(sbBrightness);

        // Darkness & Contrast SeekBars (-30..+30 — ported from ESP32-S3 AirPrint Tone LUT)
        final TextView tvDarkness = makeSectionLabel("Độ đậm mực (Darkness): 0");
        root.addView(tvDarkness);
        final SeekBar sbDarkness = new SeekBar(this);
        sbDarkness.setMax(60);
        sbDarkness.setProgress(30);
        sbDarkness.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int val = progress - 30;
                tvDarkness.setText("Độ đậm mực (Darkness): " + (val > 0 ? "+" : "") + val);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        root.addView(sbDarkness);

        final TextView tvContrast = makeSectionLabel("Độ tương phản (Contrast): 0");
        root.addView(tvContrast);
        final SeekBar sbContrast = new SeekBar(this);
        sbContrast.setMax(60);
        sbContrast.setProgress(30);
        sbContrast.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int val = progress - 30;
                tvContrast.setText("Độ tương phản (Contrast): " + (val > 0 ? "+" : "") + val);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        root.addView(sbContrast);

        final CheckBox cbFastMode = new CheckBox(this);
        cbFastMode.setText("Chế độ nhanh 150 DPI (tối ưu cho file lớn)");
        root.addView(cbFastMode);

        // Async preview + PDF page count loader
        final File[] preCopiedFile = new File[1];
        if (!isPrn) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String tmpExt = isPdf ? ".pdf" : (ext.isEmpty() ? ".bin" : "." + ext);
                        File f = PrintJobManager.getInstance().copyUriToSpool(
                                MyActivity.this, uri, "preview_" + System.currentTimeMillis() + tmpExt);
                        preCopiedFile[0] = f;
                        int sniffed = PrintJobManager.sniffFileMagicType(f);
                        final boolean detectedPdf = isPdf || (sniffed == PrintJob.TYPE_PDF);
                        final int pageCount = detectedPdf ? CanonG1010RasterEncoder.getPdfPageCount(f) : 1;
                        final Bitmap thumb = detectedPdf
                                ? CanonG1010RasterEncoder.renderPdfPagePreview(f, 0, 520, 400)
                                : CanonG1010RasterEncoder.decodeSampledBitmap(f, 520, 400);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (thumb != null) {
                                    ivPreview.setImageBitmap(thumb);
                                } else {
                                    ivPreview.setVisibility(View.GONE);
                                }
                                if (detectedPdf && pageCount > 0) {
                                    tvFileInfo.setText(displayName + " (" + pageCount + " trang)");
                                    if (etToPage.getText().toString().trim().isEmpty()) {
                                        etToPage.setText(String.valueOf(pageCount));
                                    }
                                } else {
                                    tvFileInfo.setText(displayName);
                                }
                            }
                        });
                    } catch (Exception ignored) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                ivPreview.setVisibility(View.GONE);
                                tvFileInfo.setText(displayName);
                            }
                        });
                    }
                }
            }).start();
        }

        new AlertDialog.Builder(this)
                .setTitle("Tùy chọn in ấn")
                .setView(scroll)
                .setPositiveButton("In ngay (Nền)", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        PrinterProfile chosen = allPrinters.get(Math.max(0, spPrinter.getSelectedItemPosition()));
                        PrinterConfig config = chosen.toPrinterConfig();
                        if (isPrn) {
                            config.setPrintMode(PrinterConfig.MODE_RAW_PASSTHROUGH);
                        } else if (chosen.supportsColor()) {
                            boolean wantColor = (spMode.getSelectedItemPosition() == 1);
                            if (chosen.isHpPrinter()) {
                                config.setPrintMode(wantColor ? PrinterConfig.MODE_HP_PDF_COLOR : PrinterConfig.MODE_HP_PDF_DIRECT);
                            } else {
                                config.setPrintMode(wantColor ? PrinterConfig.MODE_CANON_G1010_COLOR : PrinterConfig.MODE_CANON_G1010_BW);
                            }
                        }

                        PrintOptions opts = new PrintOptions();
                        opts.copies = parsePositiveInt(etCopies.getText().toString(), 1, 20);
                        int pIdx = Math.max(0, Math.min(PrintOptions.ALL_PAPER_CODES.length - 1, spPaper.getSelectedItemPosition()));
                        opts.paperSize = PrintOptions.ALL_PAPER_CODES[pIdx];
                        opts.orientation = spOrient.getSelectedItemPosition();
                        opts.autoRotate = (opts.orientation == PrintOptions.ORIENTATION_AUTO);
                        opts.scaleMode = spScale.getSelectedItemPosition();
                        opts.ditherMode = spDither.getSelectedItemPosition();
                        opts.photoColorEnhance = (opts.ditherMode == PrintOptions.DITHER_PHOTO_JJN);
                        opts.brightness = sbBrightness.getProgress() - 40;
                        opts.darkness = sbDarkness.getProgress() - 30;
                        opts.contrast = sbContrast.getProgress() - 30;
                        opts.fastLowMemMode = cbFastMode.isChecked();
                        if (isPdf) {
                            opts.fromPage = parsePositiveInt(etFromPage.getText().toString(), 1, 99999);
                            String toStr = etToPage.getText().toString().trim();
                            opts.toPage = toStr.isEmpty() ? Integer.MAX_VALUE : parsePositiveInt(toStr, opts.fromPage, 99999);
                            opts.pageFilter = spPageFilter.getSelectedItemPosition();
                            opts.reverseOrder = cbReverse.isChecked();
                        }

                        if (preCopiedFile[0] != null && preCopiedFile[0].exists()) {
                            int jobType = PrintJobManager.detectJobType(preCopiedFile[0], ext, mimeType, config);
                            PrintJobManager.getInstance().enqueueSpoolFile(
                                    MyActivity.this, preCopiedFile[0], displayName, jobType, config, opts, null);
                            preCopiedFile[0] = null;
                        } else {
                            PrintJobManager.getInstance().enqueueUri(MyActivity.this, uri, config, opts);
                        }
                        Toast.makeText(MyActivity.this, "Đã đưa '" + displayName + "' vào hàng đợi in nền!", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Hủy", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (preCopiedFile[0] != null && preCopiedFile[0].exists()) {
                            try { preCopiedFile[0].delete(); } catch (Exception ignored) {}
                        }
                    }
                })
                .show();
    }

    private void showMultiPhotoPrintOptionsDialog(final List<Uri> uris) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(44, 24, 44, 16);
        scroll.addView(root);

        TextView tvInfo = new TextView(this);
        tvInfo.setText("Đã chọn " + uris.size() + " ảnh -> " + mActivePrinter.getName());
        tvInfo.setTextColor(0xFF0F172A);
        tvInfo.setTextSize(14f);
        tvInfo.setTypeface(null, android.graphics.Typeface.BOLD);
        tvInfo.setPadding(0, 0, 0, 12);
        root.addView(tvInfo);

        root.addView(makeSectionLabel("Bố cục ghép ảnh (N-up):"));
        final Spinner spLayout = new Spinner(this);
        spLayout.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"1 ảnh / trang A4", "2 ảnh / trang A4", "4 ảnh / trang A4"}));
        root.addView(spLayout);

        final boolean multiSupportsColor = mActivePrinter.supportsColor();
        final Spinner spMode = new Spinner(this);
        if (multiSupportsColor) {
            root.addView(makeSectionLabel("Chế độ màu:"));
            spMode.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                    new String[]{"Đen trắng (Tốc độ cao)", "In màu (Color)"}));
            boolean defColor = PrinterConfig.MODE_CANON_G1010_COLOR.equals(mActivePrinter.getPrintMode())
                    || PrinterConfig.MODE_HP_PDF_COLOR.equals(mActivePrinter.getPrintMode());
            spMode.setSelection(defColor ? 1 : 0);
            root.addView(spMode);
        }

        root.addView(makeSectionLabel("Tỉ lệ ảnh trong khổ giấy:"));
        final Spinner spMultiScale = new Spinner(this);
        spMultiScale.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{
                        PrintOptions.getScaleModeName(PrintOptions.SCALE_FIT_MARGIN),
                        PrintOptions.getScaleModeName(PrintOptions.SCALE_FIT_NO_MARGIN),
                        PrintOptions.getScaleModeName(PrintOptions.SCALE_CROP_FILL),
                        PrintOptions.getScaleModeName(PrintOptions.SCALE_BINDING_WIDE)
                }));
        root.addView(spMultiScale);

        final CheckBox cbNupBorder = new CheckBox(this);
        cbNupBorder.setText("Kẻ khung viền mỏng quanh từng ảnh (N-up)");
        cbNupBorder.setChecked(true);
        root.addView(cbNupBorder);

        root.addView(makeSectionLabel("Thuật toán xử lý ảnh:"));
        final Spinner spDither = new Spinner(this);
        spDither.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{
                        PrintOptions.getDitherName(PrintOptions.DITHER_FLOYD_STEINBERG),
                        PrintOptions.getDitherName(PrintOptions.DITHER_ORDERED_BAYER),
                        PrintOptions.getDitherName(PrintOptions.DITHER_THRESHOLD),
                        PrintOptions.getDitherName(PrintOptions.DITHER_PHOTO_JJN)
                }));
        root.addView(spDither);

        new AlertDialog.Builder(this)
                .setTitle("In nhiều ảnh (" + uris.size() + " ảnh)")
                .setView(scroll)
                .setPositiveButton("In ngay (Nền)", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        PrinterConfig config = mActivePrinter.toPrinterConfig();
                        if (multiSupportsColor) {
                            boolean wantColor = (spMode.getSelectedItemPosition() == 1);
                            if (mActivePrinter.isHpPrinter()) {
                                config.setPrintMode(wantColor ? PrinterConfig.MODE_HP_PDF_COLOR : PrinterConfig.MODE_HP_PDF_DIRECT);
                            } else {
                                config.setPrintMode(wantColor ? PrinterConfig.MODE_CANON_G1010_COLOR : PrinterConfig.MODE_CANON_G1010_BW);
                            }
                        }
                        PrintOptions opts = new PrintOptions();
                        opts.copies = mActivePrinter.getCopies();
                        int lay = spLayout.getSelectedItemPosition();
                        opts.photosPerPage = (lay == 1) ? 2 : (lay == 2 ? 4 : 1);
                        opts.scaleMode = spMultiScale.getSelectedItemPosition();
                        opts.nupBorder = cbNupBorder.isChecked();
                        opts.ditherMode = spDither.getSelectedItemPosition();
                        opts.photoColorEnhance = (opts.ditherMode == PrintOptions.DITHER_PHOTO_JJN);
                        PrintJobManager.getInstance().enqueueMultipleImages(MyActivity.this, uris, config, opts);
                        Toast.makeText(MyActivity.this, "Đã đưa " + uris.size() + " ảnh vào hàng đợi in nền!", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF475569);
        tv.setTextSize(12f);
        tv.setPadding(0, 10, 0, 4);
        return tv;
    }

    private int parsePositiveInt(String s, int def, int max) {
        try {
            int v = Integer.parseInt(s.trim());
            if (v < 1) return def;
            return Math.min(v, max);
        } catch (Exception e) {
            return def;
        }
    }

    // ---- Print Queue & History Dialog ----

    private void showPrintQueueDialog() {
        ScrollView scroll = new ScrollView(this);
        mQueueDialogList = new LinearLayout(this);
        mQueueDialogList.setOrientation(LinearLayout.VERTICAL);
        mQueueDialogList.setPadding(32, 20, 32, 20);
        scroll.addView(mQueueDialogList);

        renderQueueDialogItems(PrintJobManager.getInstance().getJobsSnapshot());

        mQueueDialog = new AlertDialog.Builder(this)
                .setTitle("Hàng đợi & Lịch sử in nền")
                .setView(scroll)
                .setPositiveButton("Đóng", null)
                .setNeutralButton("Xóa đã xong", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        PrintJobManager.getInstance().clearFinished();
                    }
                })
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialog) {
                        mQueueDialog = null;
                        mQueueDialogList = null;
                    }
                })
                .show();
    }

    private void rebootEsp32Server(final String ip) {
        Toast.makeText(this, "Đang gửi lệnh khởi động lại ESP32 (" + ip + ")...", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    java.net.URL url = new java.net.URL("http://" + ip + "/api/reboot");
                    java.net.HttpURLConnection conn = (java.net.HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setConnectTimeout(5000);
                    conn.setReadTimeout(5000);
                    final int code = conn.getResponseCode();
                    conn.disconnect();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (code >= 200 && code < 300) {
                                Toast.makeText(MyActivity.this, "Đã gửi lệnh khởi động lại ESP32 (" + ip + ") thành công!", Toast.LENGTH_LONG).show();
                            } else {
                                Toast.makeText(MyActivity.this, "ESP32 phản hồi HTTP " + code + " (chỉ hỗ trợ trên ESP32-S3 AirPrint).", Toast.LENGTH_LONG).show();
                            }
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(MyActivity.this, "Không gửi được /api/reboot tới " + ip + ": " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }

    private void renderQueueDialogItems(List<PrintJob> jobs) {
        if (mQueueDialogList == null) return;
        mQueueDialogList.removeAllViews();

        int totalCount = (jobs != null) ? jobs.size() : 0;
        int activeCount = 0, doneCount = 0, failCount = 0;
        if (jobs != null) {
            for (PrintJob j : jobs) {
                if (j.isActive()) activeCount++;
                else if (j.status == PrintJob.STATUS_COMPLETED) doneCount++;
                else if (j.status == PrintJob.STATUS_FAILED) failCount++;
            }
        }

        // Session statistics bar
        TextView tvStats = new TextView(this);
        tvStats.setText("Thống kê phiên: Tổng " + totalCount
                + "  •  Đang in: " + activeCount
                + "  •  Xong: " + doneCount
                + "  •  Lỗi: " + failCount);
        tvStats.setTextColor(0xFF0F766E);
        tvStats.setTextSize(12.5f);
        tvStats.setTypeface(null, android.graphics.Typeface.BOLD);
        tvStats.setPadding(8, 0, 8, 12);
        mQueueDialogList.addView(tvStats);

        // Filter row (All / Active / Completed / Failed)
        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setPadding(0, 0, 0, 14);
        String[] filterLabels = new String[]{"Tất cả", "Đang in", "Thành công", "Lỗi"};
        for (int i = 0; i < filterLabels.length; i++) {
            final int idx = i;
            TextView chip = new TextView(this);
            chip.setText(filterLabels[i]);
            chip.setTextSize(12f);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(14, 10, 14, 10);
            boolean selected = (mQueueFilterMode == i);
            chip.setTextColor(selected ? 0xFFFFFFFF : 0xFF334155);
            chip.setBackgroundColor(selected ? 0xFF1A73E8 : 0xFFE2E8F0);
            chip.setTypeface(null, selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            clp.setMargins(i == 0 ? 0 : 6, 0, 0, 0);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mQueueFilterMode = idx;
                    renderQueueDialogItems(PrintJobManager.getInstance().getJobsSnapshot());
                }
            });
            filterRow.addView(chip);
        }
        mQueueDialogList.addView(filterRow);

        List<PrintJob> filtered = new ArrayList<PrintJob>();
        if (jobs != null) {
            for (PrintJob j : jobs) {
                if (mQueueFilterMode == 0
                        || (mQueueFilterMode == 1 && j.isActive())
                        || (mQueueFilterMode == 2 && j.status == PrintJob.STATUS_COMPLETED)
                        || (mQueueFilterMode == 3 && j.status == PrintJob.STATUS_FAILED)) {
                    filtered.add(j);
                }
            }
        }

        if (filtered.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(totalCount == 0 ? "Chưa có lệnh in nào trong hàng đợi." : "Không có lệnh in nào thuộc bộ lọc này.");
            empty.setTextColor(0xFF64748B);
            empty.setPadding(8, 24, 8, 24);
            mQueueDialogList.addView(empty);
            return;
        }

        for (final PrintJob job : filtered) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(20, 16, 20, 16);
            int bgColor = job.isRunning() ? 0xFFEFF6FF
                    : (job.status == PrintJob.STATUS_FAILED ? 0xFFFEF2F2 : 0xFFF8FAFC);
            item.setBackgroundColor(bgColor);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 0, 10);
            item.setLayoutParams(lp);

            LinearLayout topRow = new LinearLayout(this);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvTitle = new TextView(this);
            tvTitle.setText(job.title + " [" + job.getStatusLabel() + "]");
            tvTitle.setTextColor(0xFF0F172A);
            tvTitle.setTextSize(13f);
            tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            topRow.addView(tvTitle);

            if (job.isActive()) {
                TextView btnCancel = new TextView(this);
                btnCancel.setText("Hủy");
                btnCancel.setTextColor(0xFFDC2626);
                btnCancel.setTypeface(null, android.graphics.Typeface.BOLD);
                btnCancel.setPadding(16, 4, 4, 4);
                btnCancel.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        PrintJobManager.getInstance().cancelJob(job.id);
                    }
                });
                topRow.addView(btnCancel);
            } else if (job.status == PrintJob.STATUS_FAILED) {
                TextView btnRetry = new TextView(this);
                btnRetry.setText("Thử lại");
                btnRetry.setTextColor(COLOR_ACTIVE);
                btnRetry.setTypeface(null, android.graphics.Typeface.BOLD);
                btnRetry.setPadding(16, 4, 4, 4);
                btnRetry.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (!PrintJobManager.getInstance().retryJob(MyActivity.this, job.id)) {
                            Toast.makeText(MyActivity.this, "Không thể thử lại lệnh này.", Toast.LENGTH_SHORT).show();
                        }
                    }
                });
                topRow.addView(btnRetry);
            }
            item.addView(topRow);

            TextView tvMsg = new TextView(this);
            tvMsg.setText(job.statusMessage + (job.isRunning() ? (" (" + job.progress + "%)") : ""));
            tvMsg.setTextColor(job.status == PrintJob.STATUS_FAILED ? 0xFFB91C1C : 0xFF475569);
            tvMsg.setTextSize(12f);
            tvMsg.setPadding(0, 4, 0, 0);
            item.addView(tvMsg);

            if (job.isRunning()) {
                ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
                pb.setMax(100);
                pb.setProgress(job.progress);
                LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 14);
                pblp.setMargins(0, 6, 0, 0);
                pb.setLayoutParams(pblp);
                item.addView(pb);
            }

            mQueueDialogList.addView(item);
        }
    }

    // ---- PrintJobManager.QueueListener (Live Non-Blocking UI Updates) ----

    @Override
    public void onQueueUpdated(List<PrintJob> jobs, PrintJob activeJob, int pendingCount) {
        mBtnViewQueue.setText(pendingCount > 0 ? ("Hàng đợi (" + pendingCount + ")") : "Hàng đợi (0)");

        if (activeJob != null && activeJob.isActive()) {
            mActiveJobId = activeJob.id;
            mBtnCancelActiveJob.setVisibility(View.VISIBLE);
            mPbPrintProgress.setVisibility(View.VISIBLE);
            mPbPrintProgress.setProgress(activeJob.progress);
            String prefix = pendingCount > 1 ? ("[1/" + pendingCount + "] ") : "";
            mTvStatus.setText(prefix + activeJob.statusMessage + " (" + activeJob.progress + "%)");
        } else {
            mActiveJobId = null;
            mBtnCancelActiveJob.setVisibility(View.GONE);
            mPbPrintProgress.setVisibility(View.GONE);
            if (jobs != null && !jobs.isEmpty()) {
                PrintJob latest = jobs.get(0);
                mTvStatus.setText(latest.statusMessage);
            } else {
                mTvStatus.setText("Sẵn sàng in tới " + mActivePrinter.getName() + " (Hỗ trợ bộ đệm nền)");
            }
        }

        if (mQueueDialog != null && mQueueDialog.isShowing()) {
            renderQueueDialogItems(jobs);
        }
    }

    @Override
    public void onJobFinished(PrintJob job) {
        if (job == null) return;
        if (job.status == PrintJob.STATUS_COMPLETED) {
            Toast.makeText(this, "In xong: " + job.title, Toast.LENGTH_SHORT).show();
        } else if (job.status == PrintJob.STATUS_FAILED) {
            Toast.makeText(this, "Lỗi in '" + job.title + "': " + job.errorMessage, Toast.LENGTH_LONG).show();
        }
    }

    // ---- Printers Tab Helpers ----

    private PrinterProfile buildProfileFromForm() {
        String name = mEtPrinterName.getText().toString().trim();
        String ip = mEtRouterIp.getText().toString().trim();
        if (ip.isEmpty()) ip = PrinterConfig.DEFAULT_ROUTER_IP;
        if (name.isEmpty()) name = "Canon G1010 (" + ip + ")";
        String proto = mRbIpp.isChecked() ? PrinterConfig.PROTOCOL_IPP
                : (mRbRaw.isChecked() ? PrinterConfig.PROTOCOL_RAW : PrinterConfig.PROTOCOL_LPR);
        int defPort = mRbIpp.isChecked() ? PrinterConfig.DEFAULT_IPP_PORT
                : (mRbRaw.isChecked() ? PrinterConfig.DEFAULT_RAW_PORT : PrinterConfig.DEFAULT_LPR_PORT);
        int port = defPort;
        try {
            port = Integer.parseInt(mEtPort.getText().toString().trim());
        } catch (NumberFormatException ignored) {}
        String queue = mEtQueueName.getText().toString().trim();
        if (queue.isEmpty()) queue = PrinterConfig.DEFAULT_LPR_QUEUE;

        String selectedMode = PrinterConfig.suggestDriverForName(name);
        if (mSpFormPrintMode != null) {
            int pos = mSpFormPrintMode.getSelectedItemPosition();
            if (pos <= 0 || pos >= ALL_FORM_DRIVER_MODES.length) {
                selectedMode = PrinterConfig.suggestDriverForName(name);
            } else {
                selectedMode = ALL_FORM_DRIVER_MODES[pos];
            }
        } else {
            selectedMode = mActivePrinter.getPrintMode();
        }
        PrinterProfile p = new PrinterProfile(name, ip, proto, port, queue, selectedMode);
        String enteredRemote = mEtVpnIp != null ? mEtVpnIp.getText().toString().trim() : "";
        p.setRemoteVpnIp(enteredRemote);
        p.setNgrokEndpoint(mActivePrinter.getNgrokEndpoint());
        int vpnPort = 0;
        try {
            String vpStr = mEtVpnPort != null ? mEtVpnPort.getText().toString().trim() : "";
            if (!vpStr.isEmpty()) vpnPort = Integer.parseInt(vpStr);
        } catch (NumberFormatException ignored) {}
        p.setRemotePort(vpnPort);
        boolean enabled = (mCbRemoteEnabled == null || mCbRemoteEnabled.isChecked());
        p.setRemoteEnabled(enabled);
        if (!enabled) {
            p.setRemoteMode(PrinterConfig.REMOTE_MODE_OFF);
        } else if (mActivePrinter.getRemoteMode() == PrinterConfig.REMOTE_MODE_OFF) {
            p.setRemoteMode(PrinterConfig.REMOTE_MODE_AUTO);
        } else {
            p.setRemoteMode(mActivePrinter.getRemoteMode());
        }
        p.setCopies(mActivePrinter.getCopies());
        return p;
    }

    private void testPerPrinterRemoteEndpoint(final PrinterProfile profile) {
        if (profile == null) return;
        final PrinterConfig cfg = profile.toPrinterConfig();
        final String targetHost;
        final int targetPort;
        final String label;
        if (cfg.hasNgrokEndpoint()) {
            targetHost = cfg.getResolvedNgrokHost();
            targetPort = cfg.getResolvedNgrokPort();
            label = "Ngrok TCP";
        } else if (cfg.hasOpenVpnEndpoint()) {
            targetHost = cfg.getResolvedRemoteHost();
            targetPort = cfg.getRemotePort();
            label = "OpenVPN";
        } else {
            Toast.makeText(MyActivity.this, "Máy '" + profile.getName() + "' chưa bật hoặc chưa nhập địa chỉ từ xa.", Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(MyActivity.this, "Đang kiểm tra " + label + " (" + targetHost + ":" + targetPort + ")...", Toast.LENGTH_SHORT).show();
        PrinterConfig testCfg = new PrinterConfig(targetHost, "", 0, false, "", PrinterConfig.REMOTE_MODE_OFF,
                profile.getProtocol(), targetPort, profile.getQueueName(), profile.getPrintMode());
        mPrintUtility.testRouterConnection(testCfg, new PrintUtility.PrintCallback() {
            @Override public void onStatusUpdate(int progressPercent, String message) {}
            @Override
            public void onSuccess(String message) {
                Toast.makeText(MyActivity.this, label + " sẵn sàng cho " + profile.getName() + "! (" + targetHost + ":" + targetPort + ")", Toast.LENGTH_LONG).show();
                checkActivePrinterOnline();
            }
            @Override
            public void onError(String errorMessage) {
                Toast.makeText(MyActivity.this,
                        "Chưa kết nối được " + label + " (" + targetHost + ":" + targetPort + "). Kiểm tra lại cấu hình trên Padavan!",
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    private void showPerPrinterRemoteConfigDialog(final PrinterProfile printer) {
        if (printer == null) return;
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(44, 28, 44, 16);
        scroll.addView(root);

        TextView tvSub = new TextView(this);
        tvSub.setText("Thiết lập đường truyền từ xa độc lập cho máy: " + printer.getName()
                + " (LAN: " + printer.getIp() + ":" + printer.getPort() + "). Không ảnh hưởng đến các máy in khác.");
        tvSub.setTextColor(0xFF475569);
        tvSub.setTextSize(12f);
        tvSub.setPadding(0, 0, 0, 10);
        root.addView(tvSub);

        root.addView(makeSectionLabel("Chế độ in từ xa riêng cho máy này:"));
        final Spinner spRemoteMode = new Spinner(this);
        spRemoteMode.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{
                        PrinterConfig.getRemoteModeName(PrinterConfig.REMOTE_MODE_OFF),
                        PrinterConfig.getRemoteModeName(PrinterConfig.REMOTE_MODE_NGROK),
                        PrinterConfig.getRemoteModeName(PrinterConfig.REMOTE_MODE_OPENVPN),
                        PrinterConfig.getRemoteModeName(PrinterConfig.REMOTE_MODE_AUTO)
                }));
        spRemoteMode.setSelection(Math.max(0, Math.min(3, printer.getRemoteMode())));
        root.addView(spRemoteMode);

        root.addView(makeSectionLabel("Địa chỉ Ngrok TCP riêng của máy này (Padavan):"));
        final EditText etNgrok = new EditText(this);
        etNgrok.setHint("VD: tcp://0.tcp.ap.ngrok.io:14523 hoặc server.ngrok.cc:12345");
        etNgrok.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etNgrok.setSingleLine(true);
        etNgrok.setText(printer.getNgrokEndpoint());
        root.addView(etNgrok);

        root.addView(makeSectionLabel("IP OpenVPN riêng của máy này (Padavan):"));
        final EditText etVpn = new EditText(this);
        etVpn.setHint("VD: 10.8.0.1 (Canon USB) hoặc 192.168.1.50 (HP)");
        etVpn.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etVpn.setSingleLine(true);
        etVpn.setText(printer.getRemoteVpnIp());
        root.addView(etVpn);

        root.addView(makeSectionLabel("Port OpenVPN riêng (để trống = dùng cổng " + printer.getPort() + "):"));
        final EditText etVpnP = new EditText(this);
        etVpnP.setHint(String.valueOf(printer.getPort()));
        etVpnP.setInputType(InputType.TYPE_CLASS_NUMBER);
        etVpnP.setSingleLine(true);
        if (printer.getRawRemotePort() > 0) etVpnP.setText(String.valueOf(printer.getRawRemotePort()));
        root.addView(etVpnP);

        new AlertDialog.Builder(this)
                .setTitle("In từ xa: " + printer.getName())
                .setView(scroll)
                .setPositiveButton("Lưu cho máy này", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        int mode = spRemoteMode.getSelectedItemPosition();
                        printer.setRemoteMode(mode);
                        printer.setNgrokEndpoint(etNgrok.getText().toString().trim());
                        printer.setRemoteVpnIp(etVpn.getText().toString().trim());
                        int rp = 0;
                        try {
                            String rpStr = etVpnP.getText().toString().trim();
                            if (!rpStr.isEmpty()) rp = Integer.parseInt(rpStr);
                        } catch (NumberFormatException ignored) {}
                        printer.setRemotePort(rp);

                        List<PrinterProfile> all = PrinterProfile.loadAll(MyActivity.this);
                        for (int i = 0; i < all.size(); i++) {
                            if (all.get(i).getId().equals(printer.getId())) {
                                all.set(i, printer);
                                break;
                            }
                        }
                        PrinterProfile.saveAll(MyActivity.this, all);
                        if (mActivePrinter != null && mActivePrinter.getId().equals(printer.getId())) {
                            printer.toPrinterConfig().save(MyActivity.this);
                        }
                        loadActivePrinterToUi();
                        checkActivePrinterOnline();
                        Toast.makeText(MyActivity.this, "Đã lưu cấu hình từ xa cho: " + printer.getName(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNeutralButton("Kiểm tra", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        PrinterProfile temp = new PrinterProfile(printer.getName(), printer.getIp(),
                                printer.getProtocol(), printer.getPort(), printer.getQueueName(), printer.getPrintMode());
                        temp.setRemoteMode(spRemoteMode.getSelectedItemPosition());
                        temp.setNgrokEndpoint(etNgrok.getText().toString().trim());
                        temp.setRemoteVpnIp(etVpn.getText().toString().trim());
                        try {
                            String rpStr = etVpnP.getText().toString().trim();
                            if (!rpStr.isEmpty()) temp.setRemotePort(Integer.parseInt(rpStr));
                        } catch (NumberFormatException ignored) {}
                        testPerPrinterRemoteEndpoint(temp);
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    private void showAddHpPrinterByIpDialog() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(44, 28, 44, 16);
        scroll.addView(root);

        TextView tvIntro = new TextView(this);
        tvIntro.setText("Thêm máy in mạng HP theo địa chỉ IP (hỗ trợ HP LaserJet Pro M402dw và các dòng HP JetDirect RAW 9100 / PDF Direct). Mỗi máy in lưu cấu hình in từ xa riêng.");
        tvIntro.setTextColor(0xFF475569);
        tvIntro.setTextSize(12f);
        tvIntro.setPadding(0, 0, 0, 10);
        root.addView(tvIntro);

        root.addView(makeSectionLabel("Tên máy in HP:"));
        final EditText etName = new EditText(this);
        etName.setText("HP LaserJet Pro M402dw");
        etName.setSingleLine(true);
        root.addView(etName);

        root.addView(makeSectionLabel("Địa chỉ IP máy in HP trong LAN:"));
        final EditText etIp = new EditText(this);
        etIp.setHint("VD: 192.168.1.50");
        etIp.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etIp.setSingleLine(true);
        root.addView(etIp);

        root.addView(makeSectionLabel("Cổng JetDirect (mặc định 9100):"));
        final EditText etPort = new EditText(this);
        etPort.setText("9100");
        etPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        etPort.setSingleLine(true);
        root.addView(etPort);

        final CheckBox cbRemote = new CheckBox(this);
        cbRemote.setText("Bật in từ xa (OpenVPN / DDNS) riêng cho máy HP này");
        cbRemote.setChecked(true);
        cbRemote.setPadding(0, 12, 0, 4);
        root.addView(cbRemote);

        root.addView(makeSectionLabel("IP / Tên miền từ xa (qua OpenVPN hoặc DDNS):"));
        final EditText etRemoteIp = new EditText(this);
        etRemoteIp.setHint("VD: 192.168.1.50 hoặc 10.8.0.x / tenmien.duckdns.org");
        etRemoteIp.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etRemoteIp.setSingleLine(true);
        root.addView(etRemoteIp);

        root.addView(makeSectionLabel("Port từ xa (để trống = dùng cổng 9100):"));
        final EditText etRemotePort = new EditText(this);
        etRemotePort.setHint("9100");
        etRemotePort.setInputType(InputType.TYPE_CLASS_NUMBER);
        etRemotePort.setSingleLine(true);
        root.addView(etRemotePort);

        new AlertDialog.Builder(this)
                .setTitle("Thêm máy in HP theo IP")
                .setView(scroll)
                .setPositiveButton("Lưu & Chọn máy HP", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String ip = etIp.getText().toString().trim();
                        if (ip.isEmpty()) {
                            Toast.makeText(MyActivity.this, "Vui lòng nhập địa chỉ IP máy in HP", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        String name = etName.getText().toString().trim();
                        if (name.isEmpty()) name = "HP Printer (" + ip + ")";
                        int port = parsePositiveInt(etPort.getText().toString(), 9100, 65535);
                        int rPort = 0;
                        try {
                            String rStr = etRemotePort.getText().toString().trim();
                            if (!rStr.isEmpty()) rPort = Integer.parseInt(rStr);
                        } catch (NumberFormatException ignored) {}

                        PrinterProfile hp = new PrinterProfile(
                                name,
                                ip,
                                PrinterConfig.PROTOCOL_RAW,
                                port,
                                PrinterConfig.DEFAULT_LPR_QUEUE,
                                PrinterConfig.MODE_HP_PDF_DIRECT
                        );
                        hp.setRemoteVpnIp(etRemoteIp.getText().toString().trim());
                        hp.setRemotePort(rPort);
                        hp.setRemoteEnabled(cbRemote.isChecked());
                        PrinterProfile.upsertAndSelect(MyActivity.this, hp);
                        loadActivePrinterToUi();
                        checkActivePrinterOnline();
                        Toast.makeText(MyActivity.this, "Đã thêm & chọn máy in HP: " + name, Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    private void startLanDiscovery() {
        mIsScanning = true;
        mContainerDiscoveredPrinters.removeAllViews();
        mPbLanScan.setVisibility(View.VISIBLE);
        mPbLanScan.setProgress(0);
        mBtnScanLan.setText("Dừng quét...");

        mLanScanner.startScan(this, null, new LanPrinterScanner.ScanListener() {
            @Override
            public void onScanStarted(String subnetPrefix) {
                mTvScanSubtitle.setText("Đang quét Bonjour/mDNS & mạng LAN " + subnetPrefix + "1 - 254...");
            }

            @Override
            public void onProgress(int scannedHosts, int totalHosts) {
                mPbLanScan.setProgress(scannedHosts);
            }

            @Override
            public void onPrinterFound(final LanPrinterScanner.DiscoveredPrinter printer) {
                addDiscoveredPrinterRow(printer);
            }

            @Override
            public void onScanFinished(List<LanPrinterScanner.DiscoveredPrinter> allFound) {
                mIsScanning = false;
                mBtnScanLan.setText("Quét lại máy in trong mạng LAN");
                mPbLanScan.setVisibility(View.GONE);
                if (allFound.isEmpty()) {
                    mTvScanSubtitle.setText("Không tìm thấy máy in tự động. Hãy nhập IP thủ công bên dưới (VD: 192.168.11.10).");
                } else {
                    mTvScanSubtitle.setText("Tìm thấy " + allFound.size() + " thiết bị in trong mạng LAN. Chạm để kết nối:");
                }
            }
        });
    }

    private void addDiscoveredPrinterRow(final LanPrinterScanner.DiscoveredPrinter dp) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(24, 20, 24, 20);
        row.setBackgroundColor(0xFFF0F7FF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 8, 0, 0);
        row.setLayoutParams(lp);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = new TextView(this);
        tvTitle.setText(dp.ip + "  (" + dp.getPortsSummary() + ")");
        tvTitle.setTextColor(0xFF0F172A);
        tvTitle.setTextSize(14f);
        tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);

        TextView tvSub = new TextView(this);
        tvSub.setText(dp.getSuggestedName());
        tvSub.setTextColor(0xFF475569);
        tvSub.setTextSize(12f);

        textCol.addView(tvTitle);
        textCol.addView(tvSub);

        TextView tvAction = new TextView(this);
        tvAction.setText("Chọn");
        tvAction.setTextColor(COLOR_ACTIVE);
        tvAction.setTypeface(null, android.graphics.Typeface.BOLD);
        tvAction.setPadding(16, 8, 8, 8);

        row.addView(textCol);
        row.addView(tvAction);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PrinterProfile profile = dp.toProfile();
                PrinterProfile.upsertAndSelect(MyActivity.this, profile);
                loadActivePrinterToUi();
                checkActivePrinterOnline();
                Toast.makeText(MyActivity.this, "Đã thêm & kết nối: " + profile.getIp(), Toast.LENGTH_SHORT).show();
            }
        });

        mContainerDiscoveredPrinters.addView(row);
    }

    private void renderSavedPrintersList() {
        mContainerSavedPrinters.removeAllViews();
        List<PrinterProfile> all = PrinterProfile.loadAll(this);
        boolean dark = AppSettings.isDarkMode(this);
        for (final PrinterProfile p : all) {
            boolean isActive = mActivePrinter != null && p.getId().equals(mActivePrinter.getId());

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(20, 18, 20, 18);
            int bgActive = dark ? 0xFF1E3A5F : 0xFFEFF6FF;
            int bgIdle = dark ? 0xFF0F172A : 0xFFF8FAFC;
            row.setBackgroundColor(isActive ? bgActive : bgIdle);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 6, 0, 0);
            row.setLayoutParams(lp);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvName = new TextView(this);
            String activeBadge = AppSettings.t(this, "  [Đang chọn]", "  [Active]");
            tvName.setText(p.getName() + (isActive ? activeBadge : ""));
            tvName.setTextColor(isActive ? (dark ? 0xFF60A5FA : COLOR_ACTIVE) : (dark ? 0xFFF1F5F9 : 0xFF1E293B));
            tvName.setTextSize(14f);
            tvName.setTypeface(null, android.graphics.Typeface.BOLD);

            TextView tvSub = new TextView(this);
            tvSub.setText(p.getSubtitle());
            tvSub.setTextColor(dark ? 0xFF94A3B8 : 0xFF64748B);
            tvSub.setTextSize(12f);

            info.addView(tvName);
            info.addView(tvSub);
            row.addView(info);

            TextView tvRemote = new TextView(this);
            tvRemote.setText(AppSettings.t(this, "Từ xa", "Remote"));
            tvRemote.setTextColor(dark ? 0xFF60A5FA : COLOR_ACTIVE);
            tvRemote.setTypeface(null, android.graphics.Typeface.BOLD);
            tvRemote.setPadding(16, 8, 12, 8);
            tvRemote.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showPerPrinterRemoteConfigDialog(p);
                }
            });
            row.addView(tvRemote);

            if (all.size() > 1) {
                TextView tvDel = new TextView(this);
                tvDel.setText(AppSettings.t(this, "Xóa", "Delete"));
                tvDel.setTextColor(dark ? 0xFFF87171 : 0xFFDC2626);
                tvDel.setPadding(20, 8, 8, 8);
                tvDel.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        PrinterProfile.delete(MyActivity.this, p.getId());
                        loadActivePrinterToUi();
                        checkActivePrinterOnline();
                    }
                });
                row.addView(tvDel);
            }

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    PrinterProfile.setActiveId(MyActivity.this, p.getId());
                    loadActivePrinterToUi();
                    checkActivePrinterOnline();
                    Toast.makeText(MyActivity.this, "Đã chuyển sang: " + p.getName(), Toast.LENGTH_SHORT).show();
                }
            });

            mContainerSavedPrinters.addView(row);
        }
    }

    private void openFilePicker(int requestCode, String[] mimeTypes, boolean allowMultiple) {
        Intent intent;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes);
            if (allowMultiple) {
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            }
        } else {
            intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.setType("*/*");
        }
        startActivityForResult(intent, requestCode);
    }

    private void showQuickNoteDialog(String initialTitle, String initialBody) {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(40, 24, 40, 12);

        final EditText etTitle = new EditText(this);
        etTitle.setHint("Tiêu đề (tùy chọn)");
        etTitle.setSingleLine(true);
        if (initialTitle != null) etTitle.setText(initialTitle);

        final EditText etBody = new EditText(this);
        etBody.setHint("Nhập nội dung cần in nhanh...");
        etBody.setMinLines(5);
        etBody.setGravity(Gravity.TOP | Gravity.LEFT);
        if (initialBody != null) etBody.setText(initialBody);

        container.addView(etTitle);
        container.addView(etBody);

        new AlertDialog.Builder(this)
                .setTitle("Quick Text Print")
                .setView(container)
                .setPositiveButton("In ngay (Nền)", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String body = etBody.getText().toString().trim();
                        if (body.isEmpty()) {
                            Toast.makeText(MyActivity.this, "Vui lòng nhập nội dung cần in", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        PrintOptions opts = new PrintOptions();
                        opts.copies = mActivePrinter.getCopies();
                        PrintJobManager.getInstance().enqueueText(
                                MyActivity.this,
                                etTitle.getText().toString(),
                                body,
                                mActivePrinter.toPrinterConfig(),
                                opts
                        );
                        Toast.makeText(MyActivity.this, "Đã đưa ghi chú vào hàng đợi in nền!", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    private void showDownloadAndPrintDialog() {
        final EditText etUrl = new EditText(this);
        etUrl.setHint("https://example.com/document.pdf");
        new AlertDialog.Builder(this)
                .setTitle("Tải PDF & In nền qua PrinterOne")
                .setView(etUrl)
                .setPositiveButton("Tải & In", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String url = etUrl.getText().toString().trim();
                        if (url.isEmpty()) {
                            Toast.makeText(MyActivity.this, "Vui lòng nhập URL", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (Util.hasConnection(MyActivity.this)) {
                            Toast.makeText(MyActivity.this, "Đang tải PDF trong nền...", Toast.LENGTH_SHORT).show();
                            final String fileName = "downloaded_" + System.currentTimeMillis() + ".pdf";
                            new FileDownloader(MyActivity.this, url, fileName) {
                                @Override
                                protected void onPostExecute(Boolean result) {
                                    if (!result) {
                                        Toast.makeText(MyActivity.this, "Tải file thất bại!", Toast.LENGTH_LONG).show();
                                    } else {
                                        String externalStorageDirectory = Environment.getExternalStorageDirectory().toString();
                                        File folder = new File(externalStorageDirectory, Constants.CONTROLLER_PDF_FOLDER);
                                        File downloaded = new File(folder, fileName);
                                        PrintOptions opts = new PrintOptions();
                                        opts.copies = mActivePrinter.getCopies();
                                        PrintJobManager.getInstance().enqueueUri(
                                                MyActivity.this,
                                                Uri.fromFile(downloaded),
                                                mActivePrinter.toPrinterConfig(),
                                                opts
                                        );
                                        Toast.makeText(MyActivity.this, "Đã tải xong & đẩy vào hàng đợi in!", Toast.LENGTH_SHORT).show();
                                    }
                                }
                            }.execute("");
                        } else {
                            Toast.makeText(MyActivity.this, "Chưa có kết nối mạng", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CODE_CCCD_FRONT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            mCccdFrontUri = data.getData();
            showIdCardComposerDialog();
            return;
        }
        if (requestCode == REQUEST_CODE_CCCD_BACK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            mCccdBackUri = data.getData();
            showIdCardComposerDialog();
            return;
        }
        if ((requestCode == REQUEST_CODE_PICK_DOCUMENT || requestCode == REQUEST_CODE_PICK_PHOTO)
                && resultCode == RESULT_OK && data != null) {
            ClipData clipData = data.getClipData();
            if (clipData != null && clipData.getItemCount() > 1) {
                List<Uri> uris = new ArrayList<Uri>();
                for (int i = 0; i < clipData.getItemCount(); i++) {
                    Uri u = clipData.getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
                if (!uris.isEmpty()) {
                    showMultiPhotoPrintOptionsDialog(uris);
                }
            } else {
                Uri uri = data.getData();
                if (uri != null) {
                    showSingleFilePrintOptionsDialog(uri, null);
                }
            }
        }
    }

    private void updateWifiSignalHeader() {
        if (mTvHeaderWifi == null) return;
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wm.isWifiEnabled()) {
                android.net.wifi.WifiInfo wi = wm.getConnectionInfo();
                if (wi != null && wi.getNetworkId() != -1) {
                    String ssid = wi.getSSID();
                    if (ssid != null) ssid = ssid.replace("\"", "");
                    if (ssid == null || ssid.isEmpty() || "<unknown ssid>".equalsIgnoreCase(ssid)) {
                        ssid = "Wi-Fi";
                    }
                    int rssi = wi.getRssi();
                    int level = WifiManager.calculateSignalLevel(rssi, 4);
                    String bars = (level >= 3) ? "▂▄▆█" : (level == 2 ? "▂▄▆░" : (level == 1 ? "▂▄░░" : "▂░░░"));
                    mTvHeaderWifi.setText("Wi-Fi: " + ssid + " • " + rssi + " dBm " + bars);
                    return;
                }
            }
            if (VpnHelper.isVpnConnected(this)) {
                mTvHeaderWifi.setText("Mạng di động • OpenVPN đang bật");
            } else {
                mTvHeaderWifi.setText("Wi-Fi: Chưa kết nối");
            }
        } catch (Exception ignored) {
            mTvHeaderWifi.setText("Wi-Fi: --");
        }
    }

    private void showIdCardComposerDialog() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(44, 28, 44, 16);
        scroll.addView(root);

        TextView tvInfo = new TextView(this);
        tvInfo.setText("Ghép 2 mặt thẻ CCCD / CMND đúng kích thước vật lý chuẩn ISO 85.6 × 54 mm trên 1 trang A4 (tự nhận khung cắt & xoay ngang tự động).");
        tvInfo.setTextColor(0xFF475569);
        tvInfo.setTextSize(12f);
        tvInfo.setPadding(0, 0, 0, 12);
        root.addView(tvInfo);

        Button btnPickFront = new Button(this);
        btnPickFront.setText(mCccdFrontUri != null ? "✓ Đã chọn Mặt trước (Bấm đổi)" : "1. Chọn ảnh Mặt trước CCCD");
        btnPickFront.setAllCaps(false);
        btnPickFront.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openFilePicker(REQUEST_CODE_CCCD_FRONT, new String[]{"image/*"}, false);
            }
        });
        root.addView(btnPickFront);

        Button btnPickBack = new Button(this);
        btnPickBack.setText(mCccdBackUri != null ? "✓ Đã chọn Mặt sau (Bấm đổi)" : "2. Chọn ảnh Mặt sau CCCD (tùy chọn)");
        btnPickBack.setAllCaps(false);
        btnPickBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openFilePicker(REQUEST_CODE_CCCD_BACK, new String[]{"image/*"}, false);
            }
        });
        root.addView(btnPickBack);

        LinearLayout rotRow = new LinearLayout(this);
        rotRow.setOrientation(LinearLayout.HORIZONTAL);
        rotRow.setPadding(0, 8, 0, 8);
        Button btnRotF = new Button(this);
        btnRotF.setText("Xoay trước (" + mCccdFrontRot + "°)");
        btnRotF.setAllCaps(false);
        btnRotF.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btnRotF.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mCccdFrontRot = (mCccdFrontRot + 90) % 360;
                ((Button) v).setText("Xoay trước (" + mCccdFrontRot + "°)");
            }
        });
        Button btnRotB = new Button(this);
        btnRotB.setText("Xoay sau (" + mCccdBackRot + "°)");
        btnRotB.setAllCaps(false);
        btnRotB.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btnRotB.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mCccdBackRot = (mCccdBackRot + 90) % 360;
                ((Button) v).setText("Xoay sau (" + mCccdBackRot + "°)");
            }
        });
        rotRow.addView(btnRotF);
        rotRow.addView(btnRotB);
        root.addView(rotRow);

        final CheckBox cbAutoCrop = new CheckBox(this);
        cbAutoCrop.setText("Tự nhận khung cắt thẻ (Auto-crop)");
        cbAutoCrop.setChecked(mCccdAutoCrop);
        root.addView(cbAutoCrop);

        final CheckBox cbCutGuide = new CheckBox(this);
        cbCutGuide.setText("Kẻ viền nét đứt hỗ trợ cắt (85.6 × 54 mm)");
        cbCutGuide.setChecked(mCccdCutGuide);
        root.addView(cbCutGuide);

        new AlertDialog.Builder(this)
                .setTitle("Ghép & In CCCD / CMND (85.6 × 54 mm)")
                .setView(scroll)
                .setPositiveButton("In ngay (A4 chuẩn)", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (mCccdFrontUri == null) {
                            Toast.makeText(MyActivity.this, "Vui lòng chọn ít nhất ảnh Mặt trước CCCD!", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        mCccdAutoCrop = cbAutoCrop.isChecked();
                        mCccdCutGuide = cbCutGuide.isChecked();
                        final Uri fUri = mCccdFrontUri;
                        final Uri bUri = mCccdBackUri;
                        Toast.makeText(MyActivity.this, "Đang ghép CCCD chuẩn 85.6 × 54 mm...", Toast.LENGTH_SHORT).show();
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                Bitmap fBmp = null, bBmp = null;
                                try {
                                    File fFile = PrintJobManager.getInstance().copyUriToSpool(MyActivity.this, fUri, "cccd_f_" + System.currentTimeMillis() + ".img");
                                    fBmp = CanonG1010RasterEncoder.decodeSampledBitmap(fFile, 2000, 2000);
                                    try { fFile.delete(); } catch (Exception ignored) {}
                                    if (bUri != null) {
                                        File bFile = PrintJobManager.getInstance().copyUriToSpool(MyActivity.this, bUri, "cccd_b_" + System.currentTimeMillis() + ".img");
                                        bBmp = CanonG1010RasterEncoder.decodeSampledBitmap(bFile, 2000, 2000);
                                        try { bFile.delete(); } catch (Exception ignored) {}
                                    }
                                    File outPdf = new File(PrintJobManager.getInstance().getSpoolDir(MyActivity.this),
                                            "CCCD_85.6x54mm_" + System.currentTimeMillis() + ".pdf");
                                    IdCardComposer.composeToA4Pdf(fBmp, bBmp, mCccdAutoCrop, mCccdFrontRot, mCccdBackRot, mCccdCutGuide, outPdf);
                                    PrintOptions opts = new PrintOptions();
                                    opts.copies = mActivePrinter.getCopies();
                                    opts.scaleMode = PrintOptions.SCALE_FIT_MARGIN;
                                    PrintJobManager.getInstance().enqueueSpoolFile(
                                            MyActivity.this, outPdf, "CCCD_85.6x54mm.pdf",
                                            PrintJob.TYPE_PDF, mActivePrinter.toPrinterConfig(), opts, null);
                                    runOnUiThread(new Runnable() {
                                        @Override
                                        public void run() {
                                            mCccdFrontUri = null;
                                            mCccdBackUri = null;
                                            Toast.makeText(MyActivity.this, "Đã ghép CCCD chuẩn 85.6 × 54 mm và đẩy vào hàng đợi in!", Toast.LENGTH_LONG).show();
                                        }
                                    });
                                } catch (final Exception e) {
                                    runOnUiThread(new Runnable() {
                                        @Override
                                        public void run() {
                                            Toast.makeText(MyActivity.this, "Lỗi ghép CCCD: " + e.getMessage(), Toast.LENGTH_LONG).show();
                                        }
                                    });
                                } finally {
                                    if (fBmp != null) fBmp.recycle();
                                    if (bBmp != null) bBmp.recycle();
                                }
                            }
                        }).start();
                    }
                })
                .setNegativeButton("Đóng", null)
                .show();
    }

    private void checkGithubLatestRelease() {
        Toast.makeText(this, "Đang kiểm tra bản mới trên GitHub...", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(
                            "https://api.github.com/repos/letinh1000/PrinterOne/releases/latest").openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(8000);
                    conn.setRequestProperty("User-Agent", "PrinterOne-Android");
                    int code = conn.getResponseCode();
                    if (code != 200) throw new Exception("HTTP " + code);
                    java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(conn.getInputStream()));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();
                    conn.disconnect();

                    org.json.JSONObject json = new org.json.JSONObject(sb.toString());
                    final String latestTag = json.optString("tag_name", "");
                    final String htmlUrl = json.optString("html_url", "https://github.com/letinh1000/PrinterOne/releases");
                    final String curVer = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                    final String latestClean = latestTag.startsWith("v") ? latestTag.substring(1) : latestTag;
                    final boolean hasNew = !latestClean.isEmpty() && !latestClean.equals(curVer);

                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (hasNew) {
                                new AlertDialog.Builder(MyActivity.this)
                                        .setTitle("Có phiên bản mới: " + latestTag)
                                        .setMessage("Phiên bản hiện tại: v" + curVer + "\nPhiên bản mới nhất trên GitHub: " + latestTag + "\n\nBạn có muốn mở trang tải bản cập nhật không?")
                                        .setPositiveButton("Tải ngay", new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(DialogInterface dialog, int which) {
                                                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(htmlUrl)));
                                            }
                                        })
                                        .setNegativeButton("Để sau", null)
                                        .show();
                            } else {
                                Toast.makeText(MyActivity.this, "Bạn đang dùng phiên bản mới nhất (v" + curVer + ")!", Toast.LENGTH_LONG).show();
                            }
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(MyActivity.this, "Không kiểm tra được cập nhật: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }

    private void applyThemeAndLanguage() {
        boolean dark = AppSettings.isDarkMode(this);
        boolean en = AppSettings.isEnglish(this);

        // 1. Theme colors (Light / Dark)
        if (mRootContainer != null) {
            mRootContainer.setBackgroundColor(dark ? 0xFF0F172A : 0xFFF6F8FA);
        }
        if (mHeaderBanner != null) {
            if (dark) mHeaderBanner.setBackgroundColor(0xFF1E293B);
            else mHeaderBanner.setBackgroundResource(R.drawable.bg_header_banner);
        }
        if (mBottomNavBar != null) {
            mBottomNavBar.setBackgroundColor(dark ? 0xFF1E293B : 0xFFFFFFFF);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            try {
                getWindow().setStatusBarColor(dark ? 0xFF0F172A : 0xFF1A73E8);
            } catch (Exception ignored) {}
        }

        mTvHeaderPrinterName.setTextColor(dark ? 0xFFF8FAFC : 0xFF0F172A);
        mTvHeaderStatus.setTextColor(dark ? 0xFFCBD5E1 : 0xFF334155);
        mTvHeaderSubtitle.setTextColor(dark ? 0xFF94A3B8 : 0xFF475569);

        styleViewTreeForTheme(mTabHome, dark);
        styleViewTreeForTheme(mTabPrinters, dark);
        styleViewTreeForTheme(mTabSettings, dark);

        // 2. Language labels (Vi / En)
        mTvNavHome.setText(en ? "Home" : "Trang chủ");
        mTvNavPrinters.setText(en ? "Add/Switch" : "Máy in");
        mTvNavSettings.setText(en ? "Settings" : "Cài đặt");

        mTvAppearanceTitle.setText(en ? "Appearance & Language" : "Giao diện & Ngôn ngữ");
        mTvThemeLabel.setText(en ? "Theme Mode:" : "Chế độ giao diện (Theme):");
        mRbThemeSystem.setText(en ? "System" : "Hệ thống");
        mRbThemeLight.setText(en ? "Light" : "Sáng");
        mRbThemeDark.setText(en ? "Dark" : "Tối");
        mTvLangLabel.setText(en ? "Language:" : "Ngôn ngữ (Language):");

        mBtnScanLan.setText(mIsScanning
                ? (en ? "Stop Scanning..." : "Dừng quét...")
                : (en ? "Scan LAN Printers" : "Quét máy in trong mạng LAN"));
        mBtnAddHpPrinter.setText(en
                ? "+ Add HP Printer by IP Address (e.g. HP M402dw)"
                : "+ Thêm máy in HP theo địa chỉ IP (VD: HP M402dw)");
        mBtnTestConnection.setText(en ? "Test" : "Kiểm tra");
        mBtnSavePrinter.setText(en ? "Save & Select Printer" : "Lưu & Chọn máy in");
        mCbRemoteEnabled.setText(en
                ? "Enable Remote Print (Ngrok TCP / OpenVPN) for this printer"
                : "Bật in từ xa qua Internet (Ngrok TCP / OpenVPN) cho máy này");

        mBtnOpenVpnConnect.setText(en ? "OpenVPN" : "Mở OpenVPN");
        mBtnTestVpnPrinter.setText(en ? "Test Remote" : "Kiểm tra từ xa");
        mBtnPadavanNgrokGuide.setText(en
                ? "Padavan Ngrok TCP Setup Guide (No VPN Needed)"
                : "Hướng dẫn Ngrok TCP trên Padavan (Không cần VPN)");
        mBtnPadavanVpnGuide.setText(en
                ? "Padavan OpenVPN Server Setup Guide"
                : "Hướng dẫn bật OpenVPN Server trên Padavan");
        mBtnDownloadAndPrint.setText(en
                ? "Download PDF from URL & Print"
                : "Tải file PDF từ URL & In ngay");
        mBtnSystemPrintSettings.setText(en
                ? "Enable Android System Print Service"
                : "Bật dịch vụ in hệ thống Android (Print Service)");

        refreshVpnStatusUi();
        renderSavedPrintersList();
    }

    private void styleViewTreeForTheme(View view, boolean dark) {
        if (view == null) return;
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) view;
            // Style cards that have elevation > 0 (card tiles)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && view.getElevation() > 0f && !(view instanceof Button)) {
                view.setBackgroundResource(dark ? R.drawable.bg_card_tile_dark : R.drawable.bg_card_tile);
            }
            for (int i = 0; i < vg.getChildCount(); i++) {
                styleViewTreeForTheme(vg.getChildAt(i), dark);
            }
        } else if (view instanceof EditText) {
            EditText et = (EditText) view;
            et.setTextColor(dark ? 0xFFF8FAFC : 0xFF0F172A);
            et.setHintTextColor(dark ? 0xFF64748B : 0xFF94A3B8);
        } else if (view instanceof RadioButton || view instanceof CheckBox) {
            ((TextView) view).setTextColor(dark ? 0xFFE2E8F0 : 0xFF1E293B);
        } else if (view instanceof TextView && !(view instanceof Button)) {
            int id = view.getId();
            if (id != R.id.btnCancelActiveJob && id != R.id.btnViewQueue && id != R.id.tvVpnStatus) {
                TextView tv = (TextView) view;
                tv.setTextColor(dark ? 0xFFE2E8F0 : 0xFF1E293B);
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        PrintJobManager.getInstance().removeListener(this);
        if (mLanScanner != null) mLanScanner.stopScan();
        // Do NOT cancel PrintJobManager jobs here - let them keep printing in background!
    }

    @Override
    public void onBackPressed() {
        if (mTabHome.getVisibility() != View.VISIBLE) {
            selectTab(0);
        } else {
            finish();
        }
    }

    @Override
    public void onMessage(int status) {
        mPrintUtility.completePrintJob();
    }

    @Override
    public void respondAfterWifiSwitch() {}

    @Override
    public void update() {
        mObservable.detach(this);
    }

    @Override
    public void updateObserver(boolean bool) {
        try { mObservable.detach(this); } catch (Exception ignored) {}
    }

    @Override
    public void updateObserverProgress(int percentage) {}
}
