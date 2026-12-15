package com.sureshkumar.PrintDemo.ui.fragments;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.support.annotation.Nullable;
import android.support.v4.app.Fragment;
import android.view.*;
import android.widget.Button;
import android.widget.Toast;
import com.sureshkumar.PrintDemo.ObservableSingleton;
import com.sureshkumar.PrintDemo.R;
import com.sureshkumar.PrintDemo.services.PrintCompleteService;
import com.sureshkumar.PrintDemo.services.PrintFragmentCommunicator;
import com.sureshkumar.PrintDemo.services.PrintUtility;
import com.sureshkumar.PrintDemo.services.PrinterConfig;
import com.sureshkumar.PrintDemo.services.WifiScanner;
import com.sureshkumar.PrintDemo.observers.Observable;
import com.sureshkumar.PrintDemo.observers.Observer;
import com.sureshkumar.PrintDemo.ui.activities.PrintFragmentActivity;

/**
 * PrintFragment updated to print via ASUS Router LPR/RAW to Canon G1010 using saved PrinterConfig.
 */
public class PrintFragment extends Fragment implements PrintCompleteService, Observer, PrintFragmentCommunicator {

    private static final int REQUEST_CODE_PICK_FILE = 2002;

    Dialog mPrintDialog;
    private Button mBtnPrint, mBtnDownloadAndPrint;
    private Activity mActivity;
    private PrintUtility mPrintUtility;
    private WifiScanner mWifiScanner;
    private WifiManager mWifiManager;
    private Observable mObservable;

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        super.onCreateView(inflater, container, savedInstanceState);
        View mView = inflater.inflate(R.layout.fragemnt_print, container, false);

        mObservable = ObservableSingleton.getInstance();
        mWifiManager = (WifiManager) mActivity.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        mWifiScanner = new WifiScanner();
        mPrintUtility = new PrintUtility(mActivity, PrintFragment.this, mWifiManager, mWifiScanner);

        mBtnPrint = (Button) mView.findViewById(R.id.btnPrint);
        mBtnDownloadAndPrint = (Button) mView.findViewById(R.id.btnDownloadAndPrint);

        mBtnPrint.setText("Select File & Print (Canon G1010)");
        mBtnDownloadAndPrint.setText("Print Test Page (ASUS Router)");

        mBtnPrint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                Intent intent;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("*/*");
                    intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", "image/*", "application/octet-stream"});
                } else {
                    intent = new Intent(Intent.ACTION_GET_CONTENT);
                    intent.setType("*/*");
                }
                startActivityForResult(intent, REQUEST_CODE_PICK_FILE);
            }
        });

        mBtnDownloadAndPrint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                PrinterConfig config = PrinterConfig.load(mActivity);
                mPrintDialog.show();
                mObservable.attach(PrintFragment.this);
                mPrintUtility.printTestPage(config, createCallback());
            }
        });

        initPrintDialog();
        return mView;
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CODE_PICK_FILE && resultCode == Activity.RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null) {
                PrinterConfig config = PrinterConfig.load(mActivity);
                mPrintDialog.show();
                mObservable.attach(PrintFragment.this);
                mPrintUtility.printUri(uri, config, createCallback());
            }
        }
    }

    private PrintUtility.PrintCallback createCallback() {
        return new PrintUtility.PrintCallback() {
            @Override
            public void onStatusUpdate(int progressPercent, String message) {
            }

            @Override
            public void onSuccess(String message) {
                if (mPrintDialog != null && mPrintDialog.isShowing()) {
                    mPrintDialog.dismiss();
                }
                Toast.makeText(mActivity, message, Toast.LENGTH_LONG).show();
            }

            @Override
            public void onError(String errorMessage) {
                if (mPrintDialog != null && mPrintDialog.isShowing()) {
                    mPrintDialog.dismiss();
                }
                Toast.makeText(mActivity, errorMessage, Toast.LENGTH_LONG).show();
            }
        };
    }

    private void initPrintDialog() {
        mPrintDialog = new Dialog(mActivity);
        mPrintDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window window = mPrintDialog.getWindow();
        if (window != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setBackgroundDrawable(new ColorDrawable(android.graphics.Color.TRANSPARENT));
        }
        mPrintDialog.setContentView(R.layout.dialog_progressbar);
        mPrintDialog.setCancelable(true);
        mPrintDialog.setCanceledOnTouchOutside(false);

        mPrintDialog.setOnKeyListener(new DialogInterface.OnKeyListener() {
            @Override
            public boolean onKey(DialogInterface dialog, int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                    AlertDialog.Builder alert = new AlertDialog.Builder(mActivity);
                    alert.setMessage("Do you want to cancel printing?");
                    alert.setPositiveButton("OK", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialogInterface, int i) {
                            dialogInterface.dismiss();
                            mPrintUtility.onPrintCancelled();
                        }
                    });
                    alert.setNegativeButton("Cancel", null);
                    alert.show();
                    return true;
                }
                return false;
            }
        });
    }

    @Override
    public void onAttach(Activity activity) {
        super.onAttach(activity);
        this.mActivity = activity;
        ((PrintFragmentActivity) activity).mPrintFragmentCommunicator = this;
    }

    @Override
    public void update() {
        try {
            if (mPrintDialog != null && mPrintDialog.isShowing()) {
                mPrintDialog.dismiss();
            }
            mObservable.detach(this);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public void updateObserver(boolean bool) {
        try {
            mObservable.detach(this);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public void updateObserverProgress(int percentage) {
    }

    @Override
    public void onMessage(int status) {
        mPrintUtility.completePrintJob();
    }

    @Override
    public void respondAfterWifiSwitch() {
    }

    @Override
    public void respondOnPrintComplete() {
    }

    @Override
    public void respondOnPrinterSelect() {
    }

    @Override
    public void respondOnPrinterSelectCancelled() {
        mPrintUtility.onPrintCancelled();
    }
}
