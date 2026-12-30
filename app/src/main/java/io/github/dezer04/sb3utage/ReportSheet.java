package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Report a Problem: what is wrong and what happened, a screenshot or two, with the log of the last game, straight to the server
 * (ReportSend). Opened from More > Help, the game's menu and an error's sheet. Nothing is sent before the player presses Send;
 * what couldn't be sent waits in My Reports for the next press.
 */
final class ReportSheet {
    static final int REQUEST_PICTURES = 42;  // TextureImport has 41: both answers come to the same activities
    private static final String TAG = "Basara";
    private static final int LONG_SIDE = 1600;
    /** The form that is open: the picture picker's answer goes there. */
    private static WeakReference<ReportSheet> open = new WeakReference<>(null);

    private final Activity activity;
    private final Reports reports;
    private final Reports.Report draft;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout kinds, pictures;
    private EditText text, contact;
    private TextView count;
    private boolean sending;  // the draft goes on its way: closing the form keeps nothing
    private volatile Thread taking;  // the pictures just chosen are still being made smaller

    private ReportSheet(Activity activity, Reports reports, Reports.Report draft) {
        this.activity = activity;
        this.reports = reports;
        this.draft = draft;
        kinds = new LinearLayout(activity);
        pictures = new LinearLayout(activity);
    }

    static Reports reports(Context context) { return new Reports(new File(context.getFilesDir(), "reports")); }

    /** Under the row's name: what it is for, or that one still waits. */
    static String about(Context context) {
        final int waiting = reports(context).waiting();
        return waiting > 0 ? String.format(Locale.ROOT, Tr.t("%d not sent yet"), waiting)
                : Tr.t("Straight to the developer, with the log of your last game.");
    }

    /** `error`: the message it comes from, or null; `kind`: one of Reports.KINDS that fits it, or null. */
    static void open(Activity activity, String error, String kind) {
        final Reports reports = reports(activity);
        final Reports.Report draft = reports.draft();
        draft.error = error;
        if (kind != null) draft.kind = kind;
        new ReportSheet(activity, reports, draft).form();
    }

    static String kindName(String kind) {
        switch (kind) {
            case "closed": return Tr.t("Game closed by itself");
            case "picture": return Tr.t("Black or wrong picture");
            case "slow": return Tr.t("Slow or hot");
            case "sound": return Tr.t("Sound");
            case "coop": return Tr.t("Co-op");
            case "character": return Tr.t("Character or mod");
            case "save": return Tr.t("Saves");
            default: return Tr.t("Something else");
        }
    }

    // --- the form -------------------------------------------------------------------------------------

    private void form() {
        final Sheet sheet = new Sheet(activity, Tr.t("Report a Problem"), null).typing();
        sheet.view(Ui.caption(activity, Tr.t("What is the problem?")));
        kinds.setOrientation(LinearLayout.VERTICAL);
        drawKinds();
        sheet.view(kinds);

        sheet.view(caption(Tr.t("What happened?")));
        text = field(Tr.t("When does it happen, and what did you do just before?"), Reports.TEXT_MOST);
        text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        text.setGravity(Gravity.TOP | Gravity.START);
        text.setMinLines(3);
        text.setMaxLines(8);
        text.setText(draft.text);
        sheet.view(text);
        count = Ui.text(activity, "", 11, Ui.MUTED);
        count.setGravity(Gravity.END);
        sheet.view(count);
        final Runnable counted = () -> count.setText(String.format(Locale.ROOT, "%d / %d", Reports.length(text.getText().toString()), Reports.TEXT_MOST));
        text.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { counted.run(); }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });
        counted.run();

        sheet.view(Ui.caption(activity, Tr.t("Screenshots (optional)")));
        drawPictures();
        sheet.view(pictures);

        sheet.view(caption(Tr.t("Contact (optional)")));
        contact = field(Tr.t("Telegram name or e-mail"), Reports.CONTACT_MOST);
        contact.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        contact.setImeOptions(EditorInfo.IME_ACTION_DONE);
        contact.setSingleLine(true);
        contact.setText(draft.contact);
        sheet.view(contact);
        sheet.view(Ui.text(activity, Tr.t("Only if you want an answer."), 12, Ui.MUTED));

        sheet.view(sentBox());
        if (!reports.all().isEmpty()) {
            sheet.view(Ui.listRow(activity, Tr.t("My Reports"), waitingLine(), v -> {
                keep();
                list(activity);
            }));
        }
        sheet.actionIf(Tr.t("Send"), true, this::send)
                .action(Tr.t("Cancel"), null, false, false, null)
                .onDismiss(() -> {
                    if (open.get() == this) open = new WeakReference<>(null);
                    if (!sending) keep();
                });
        open = new WeakReference<>(this);
        sheet.show();
    }

    private String waitingLine() {
        final int waiting = reports.waiting();
        return waiting > 0 ? String.format(Locale.ROOT, Tr.t("%d not sent yet"), waiting) : null;
    }

    private View caption(String value) {
        final TextView view = Ui.caption(activity, value);
        view.setPadding(0, dp(8), 0, 0);
        return view;
    }

    private EditText field(String hint, int most) {
        final EditText field = new EditText(activity);
        field.setHint(hint);
        field.setTextColor(Ui.TEXT);
        field.setHintTextColor(Ui.MUTED);
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        field.setBackground(Ui.touchBox(activity, Ui.RAISED, Ui.BORDER, Ui.RADIUS_CONTROL));
        field.setPadding(dp(12), dp(10), dp(12), dp(10));
        // The limit counts characters; this one counts an emoji as two and more, so it is only a stop for a pasted book.
        field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(most * 2)});
        return field;
    }

    private void drawKinds() {
        Ui.redraw(kinds, () -> {
            kinds.removeAllViews();
            final Wrap wrap = new Wrap(activity, dp(8));
            for (String kind : Reports.KINDS) {
                final TextView chip = Ui.chip(activity, kindName(kind), kind.equals(draft.kind), true, v -> {
                    draft.kind = kind;
                    drawKinds();
                });
                chip.setMinHeight(dp(40));
                wrap.addView(chip);
            }
            kinds.addView(wrap, Ui.matchWidth(0));
        });
    }

    private void drawPictures() {
        Ui.redraw(pictures, () -> {
            pictures.removeAllViews();
            for (int i = 0; i < Reports.PICTURES; ++i) {
                final int at = i;
                if (!draft.picture(i).isFile()) continue;
                final FrameLayout tile = new FrameLayout(activity);
                final ImageView image = new ImageView(activity);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setImageBitmap(small(draft.picture(i)));
                image.setBackground(Ui.box(activity, Ui.RAISED, 0, Ui.RADIUS_CONTROL));
                image.setClipToOutline(true);
                tile.addView(image, new FrameLayout.LayoutParams(dp(112), dp(72)));
                final TextView away = Ui.text(activity, "×", 18, Ui.TEXT);
                away.setGravity(Gravity.CENTER);
                away.setBackground(Ui.touchBox(activity, 0xCC141012, Ui.BORDER_STRONG, Ui.RADIUS_PILL));
                away.setContentDescription(Tr.t("Remove"));
                away.setOnClickListener(v -> {
                    draft.removePicture(at);
                    drawPictures();
                });
                tile.addView(away, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.TOP | Gravity.END));
                final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(112), dp(72));
                params.rightMargin = dp(8);
                pictures.addView(tile, params);
            }
            if (draft.pictures() < Reports.PICTURES) {
                final TextView add = Ui.chip(activity, "+  " + Tr.t("Add"), false, true, v -> pick());
                add.setBackground(Ui.touchBox(activity, Ui.RAISED, Ui.BORDER_STRONG, Ui.RADIUS_CONTROL));
                pictures.addView(add, new LinearLayout.LayoutParams(dp(112), draft.pictures() > 0 ? dp(72) : dp(44)));
            }
        });
    }

    /** What goes with it and what doesn't, and the list of the files. */
    private View sentBox() {
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(10), dp(12), dp(8));
        box.setBackground(Ui.box(activity, Ui.CARD, Ui.BORDER, Ui.RADIUS_CARD));
        box.addView(Ui.text(activity, Tr.t("Sent with it: phone model, app version, settings, installed mods, and the last game logs."), 12.5f, Ui.SECONDARY));
        box.addView(Ui.text(activity, Tr.t("Not sent: your saves, your account code, and game files."), 12.5f, Ui.SECONDARY), Ui.matchWidth(dp(4)));
        final TextView show = Ui.text(activity, Tr.t("Show Contents"), 13, Ui.GOLD2);
        show.setGravity(Gravity.CENTER_VERTICAL);
        show.setMinHeight(dp(44));
        show.setPadding(dp(4), 0, dp(4), 0);
        show.setBackground(Ui.touchBox(activity, 0, 0, Ui.RADIUS_CONTROL));
        show.setOnClickListener(v -> contents());
        box.addView(show, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return box;
    }

    /** What was typed, for the next time the form opens; an empty form leaves nothing. */
    private void keep() {
        draft.text = text.getText().toString();
        draft.contact = contact.getText().toString();
        //noinspection ResultOfMethodCallIgnored
        draft.zip().delete();  // the next one is of then
        try {
            if (draft.text.trim().isEmpty() && draft.contact.trim().isEmpty() && draft.pictures() == 0) reports.delete(draft);
            else reports.save(draft);
        } catch (IOException e) {
            Log.w(TAG, "report: the draft isn't kept", e);
        }
    }

    // --- pictures -------------------------------------------------------------------------------------

    private void pick() {
        keep();  // the phone may end the app behind the picker
        final int free = Reports.PICTURES - draft.pictures();
        final Intent picker = new Intent(Build.VERSION.SDK_INT >= 33 ? MediaStore.ACTION_PICK_IMAGES : Intent.ACTION_GET_CONTENT).setType("image/*");
        if (Build.VERSION.SDK_INT < 33) picker.addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, free > 1);
        else if (free > 1) picker.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, free);  // 1 is not allowed here, and is what it does without
        try {
            activity.startActivityForResult(picker, REQUEST_PICTURES);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(activity, Tr.t("This phone has no file picker."), Toast.LENGTH_LONG).show();
        }
    }

    /** The activities' onActivityResult; true when it was the picture picker's. */
    static boolean onResult(Activity activity, int request, int result, Intent data) {
        if (request != REQUEST_PICTURES) return false;
        final List<Uri> uris = new ArrayList<>();
        if (result == Activity.RESULT_OK && data != null) {
            final ClipData clip = data.getClipData();
            for (int i = 0; clip != null && i < clip.getItemCount(); ++i) uris.add(clip.getItemAt(i).getUri());
            if (uris.isEmpty() && data.getData() != null) uris.add(data.getData());
        }
        ReportSheet form = open.get();
        if (form == null || form.activity != activity) {  // the activity was made anew meanwhile: so is the form, with what was typed
            final Reports reports = reports(activity);
            form = new ReportSheet(activity, reports, reports.draft());
            form.form();
        }
        if (!uris.isEmpty()) form.take(uris);
        return true;
    }

    private void take(List<Uri> uris) {
        final Context app = activity.getApplicationContext();
        taking = new Thread(() -> {
            boolean unread = false;
            for (Uri uri : uris) {
                final int at = draft.pictures();
                if (at >= Reports.PICTURES) break;
                try {
                    shrink(app, uri, draft.picture(at));
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    Log.w(TAG, "report: a picture", e);
                    unread = true;
                }
            }
            final boolean problem = unread;
            main.post(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                drawPictures();
                if (problem) Toast.makeText(activity, Tr.t("This picture can't be read."), Toast.LENGTH_LONG).show();
            });
        }, "report-picture");
        taking.start();
    }

    /** Drawn anew as a JPEG: small enough to send, and without what a camera writes into its files (where and when). */
    private static void shrink(Context context, Uri uri, File to) throws IOException {
        final Bitmap picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(), uri), (decoder, info, source) -> {
            final int w = info.getSize().getWidth(), h = info.getSize().getHeight(), side = Math.max(w, h);
            if (side > LONG_SIDE) decoder.setTargetSize(Math.max(1, w * LONG_SIDE / side), Math.max(1, h * LONG_SIDE / side));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        java.nio.file.Files.createDirectories(to.getParentFile().toPath());
        final File part = new File(to.getPath() + ".tmp");
        try {
            for (int quality = 88; ; quality -= 14) {
                try (OutputStream out = new FileOutputStream(part)) {
                    if (!picture.compress(Bitmap.CompressFormat.JPEG, quality, out)) throw new IOException("not written");
                }
                if (part.length() <= ReportSend.PICTURE) break;
                if (quality < 20) throw new IOException("too large");
            }
            if (!part.renameTo(to)) throw new IOException("not renamed");
        } finally {
            picture.recycle();
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
    }

    private Bitmap small(File file) {
        final android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
        options.inSampleSize = 4;
        return android.graphics.BitmapFactory.decodeFile(file.getPath(), options);
    }

    // --- the log --------------------------------------------------------------------------------------

    /** The zip in the draft's folder, made once a form. Off the UI thread. */
    private synchronized void makeZip() {
        if (draft.zip().isFile()) return;
        final File part = new File(draft.dir, "log.zip.tmp");
        try {
            java.nio.file.Files.createDirectories(draft.dir.toPath());
            LogShare.reportZip(activity.getApplicationContext(), draft.error, part, ReportSend.ZIP);
            if (!part.renameTo(draft.zip())) throw new IOException("not renamed");
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "report: no log", e);  // what the player wrote is worth sending without it
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
    }

    private void contents() {
        Toast.makeText(activity, Tr.t("Preparing the log..."), Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            makeZip();
            final List<String[]> files = new ArrayList<>();
            try (ZipFile zip = new ZipFile(draft.zip())) {
                for (ZipEntry entry : Collections.list(zip.entries())) files.add(new String[] {entry.getName(), size(entry.getSize())});
            } catch (IOException e) {
                files.add(new String[] {Tr.t("Could not make the log: ") + e.getMessage(), ""});
            }
            main.post(() -> {
                final LinearLayout list = new LinearLayout(activity);
                list.setOrientation(LinearLayout.VERTICAL);
                for (String[] file : files) {
                    final LinearLayout row = new LinearLayout(activity);
                    row.setPadding(0, dp(3), 0, dp(3));
                    row.addView(Ui.text(activity, file[0], 12.5f, Ui.TEXT), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    row.addView(Ui.text(activity, "  " + file[1], 12.5f, Ui.MUTED));
                    list.addView(row);
                }
                new Sheet(activity, Tr.t("What Is Sent"), Tr.t("Addresses, e-mails and codes in the logs are blacked out."))
                        .view(list).action(Tr.t("Close"), null, true, false, null).show();
            });
        }, "report-contents").start();
    }

    private static String size(long bytes) {
        return bytes >= 1 << 20 ? String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0) : (bytes + 1023 >> 10) + " KB";
    }

    // --- sending -------------------------------------------------------------------------------------

    /** True when the form may close: the report is on its way. */
    private boolean send() {
        if (draft.kind.isEmpty()) return missing(Tr.t("Choose what the problem is."), kinds);
        if (Reports.length(text.getText().toString().trim()) < Reports.TEXT_LEAST) return missing(Tr.t("Write a few more words."), text);
        draft.text = text.getText().toString().trim();
        draft.contact = contact.getText().toString().trim();
        sending = true;
        new Sending(activity, reports, null).start(() -> {
            final Thread pictures = taking;
            try {
                if (pictures != null) pictures.join(20000);
            } catch (InterruptedException ignored) {
            }
            makeZip();
            return reports.finish(draft, System.currentTimeMillis());
        }, () -> new ReportSheet(activity, reports, draft).form());
        return true;
    }

    private boolean missing(String what, View where) {
        Toast.makeText(activity, what, Toast.LENGTH_SHORT).show();
        where.requestFocus();
        where.requestRectangleOnScreen(new android.graphics.Rect(0, 0, where.getWidth(), where.getHeight()));
        return false;
    }

    private interface Maker { Reports.Report make() throws IOException; }

    /** One report on its way: the bar, Cancel, and what the server said. */
    private static final class Sending {
        private final Activity activity;
        private final Reports reports;
        private final Runnable after;  // the list it was started from
        private final Handler main = new Handler(Looper.getMainLooper());
        private volatile boolean cancelled;
        private Sheet sheet;
        private ProgressBar bar;
        private TextView label;

        Sending(Activity activity, Reports reports, Runnable after) {
            this.activity = activity;
            this.reports = reports;
            this.after = after;
        }

        /** `unmade`: the phone could not put the report together (its storage is full). */
        void start(Maker maker, Runnable unmade) {
            bar = ModsPage.progressBar(activity);
            label = Ui.text(activity, Tr.t("Preparing the log..."), 13, Ui.SECONDARY);
            sheet = new Sheet(activity, Tr.t("Sending the Report"), null).view(bar).view(label).cancelable(false);
            sheet.actionStay(Tr.t("Cancel"), false, button -> cancelled = true);
            sheet.show();
            final Context app = activity.getApplicationContext();
            new Thread(() -> {
                Reports.Report report = null;
                ReportSend.Answer answer;
                try {
                    report = maker.make();
                    final long[] shown = {0};
                    answer = cancelled ? new ReportSend.Answer(ReportSend.Result.CANCELLED, null, null, "")
                            : new ReportSend(site(), BuildConfig.VERSION_NAME).send(reports.meta(report, phone(app)), report.files(), () -> cancelled, (done, total) -> {
                                final long now = System.nanoTime() / 1000000;
                                if (done < total && now - shown[0] < 100) return;
                                shown[0] = now;
                                main.post(() -> show(done, total));
                            });
                    if (answer.result == ReportSend.Result.SENT) reports.sent(report, answer.id, answer.key);
                } catch (IOException | RuntimeException e) {
                    answer = new ReportSend.Answer(ReportSend.Result.LATER, null, null, String.valueOf(e));
                }
                if (answer.result != ReportSend.Result.SENT) Log.w(TAG, "report not sent: " + answer.result + " " + answer.why);
                final Reports.Report r = report;
                final ReportSend.Answer a = answer;
                main.post(() -> {
                    sheet.dismiss();
                    if (r != null) {
                        end(r, a);
                    } else if (!activity.isFinishing() && !activity.isDestroyed()) {
                        Toast.makeText(activity, Tr.t("Could not make the log: ") + a.why, Toast.LENGTH_LONG).show();
                        unmade.run();
                    }
                });
            }, "report-send").start();
        }

        private void show(long done, long total) {
            bar.setIndeterminate(done >= total);  // all of it is there: the server looks at it
            bar.setProgress((int) (done * 1000 / Math.max(1, total)));
            label.setText(String.format(Locale.ROOT, Tr.t("%.1f of %.1f MB"), done / 1048576.0, total / 1048576.0));
        }

        private void end(Reports.Report r, ReportSend.Answer a) {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            if (after != null) after.run();
            switch (a.result) {
                case SENT: done(r); return;
                case CANCELLED: Toast.makeText(activity, Tr.t("Cancelled. The report is kept in My Reports."), Toast.LENGTH_LONG).show(); return;
                default: break;
            }
            final boolean pictures = a.result == ReportSend.Result.TOO_BIG && r.pictures() > 0;
            final String why = a.result == ReportSend.Result.NO_NETWORK ? Tr.t("No connection. The report is kept on this phone: My Reports sends it later.")
                    : a.result == ReportSend.Result.TOO_MANY ? Tr.t("Too many reports in a short time. This one is kept on this phone: try again later from My Reports.")
                    : a.result == ReportSend.Result.CLOSED ? Tr.t("Reports are closed for now. You can send the log by Telegram instead.")
                    : pictures ? Tr.t("The report is too big. Send it without the pictures?")
                    : a.result == ReportSend.Result.TOO_BIG || a.result == ReportSend.Result.REFUSED ? Tr.t("The server can't take this report. You can send the log by Telegram instead.")
                    : Tr.t("The server doesn't answer right now. The report is kept on this phone: My Reports sends it later.");
            final Sheet sheet = new Sheet(activity, Tr.t("Not sent yet"), why);
            if (pictures) {
                sheet.action(Tr.t("Send Without Pictures"), null, true, false, () -> {
                    for (int i = Reports.PICTURES - 1; i >= 0; --i) r.removePicture(i);
                    again(activity, reports, r, after);
                });
            } else if (a.result == ReportSend.Result.NO_NETWORK || a.result == ReportSend.Result.LATER) {
                sheet.action(Tr.t("Try Again"), null, true, false, () -> again(activity, reports, r, after));
            } else if (a.result != ReportSend.Result.TOO_MANY) {
                sheet.action(Tr.t("Send Log to Telegram"), null, true, false, () -> LogShare.sendToTelegram(activity, kindName(r.kind) + "\n" + r.text));
            }
            sheet.action(Tr.t("Close"), null, false, false, null).show();
        }

        private void done(Reports.Report r) {
            final TextView number = Ui.display(activity, r.id, 30, Ui.GOLD2);
            number.setGravity(Gravity.CENTER);
            number.setPadding(0, dp(activity, 10), 0, dp(activity, 6));
            number.setTextIsSelectable(true);
            new Sheet(activity, Tr.t("Report Sent"), Tr.t("Thank you. This is your report number:"))
                    .view(number)
                    .action(Tr.t("Done"), null, true, false, null)
                    .action(Tr.t("Copy Number"), null, false, false, () -> copy(activity, r.id))
                    .show();
        }
    }

    static void again(Activity activity, Reports reports, Reports.Report r, Runnable after) {
        new Sending(activity, reports, after).start(() -> r, null);
    }

    /** The server; a test puts another one here. */
    static String site = ReportSend.SITE;
    private static String site() { return site; }

    private static Map<String, Object> phone(Context context) {
        final Map<String, Object> phone = new HashMap<>();
        phone.put("app", BuildConfig.VERSION_NAME);
        phone.put("code", BuildConfig.VERSION_CODE);
        phone.put("device", Build.MANUFACTURER + " " + Build.MODEL);
        phone.put("android", Build.VERSION.RELEASE);
        phone.put("gpu", DeviceProfile.gpuName());
        phone.put("language", Tr.resolve(new AppSettings(context).language()) == Tr.INDONESIAN ? "id" : "en");
        return phone;
    }

    private static void copy(Activity activity, String number) {
        final ClipboardManager clip = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clip == null) return;
        clip.setPrimaryClip(ClipData.newPlainText("SB3Utage", number));
        Toast.makeText(activity, Tr.t("Copied."), Toast.LENGTH_SHORT).show();
    }

    // --- My Reports ----------------------------------------------------------------------------------

    static void list(Activity activity) {
        final Reports reports = reports(activity);
        final LinearLayout rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        final Runnable[] draw = new Runnable[1];
        final Sheet[] sheet = new Sheet[1];
        draw[0] = () -> Ui.redraw(rows, () -> {
            rows.removeAllViews();
            for (Reports.Report r : reports.all()) rows.addView(row(activity, reports, r, draw[0]), Ui.matchWidth(rows.getChildCount() == 0 ? 0 : Ui.dp(activity, 8)));
            if (rows.getChildCount() == 0) sheet[0].dismiss();
        });
        sheet[0] = new Sheet(activity, Tr.t("My Reports"), null).view(rows).action(Tr.t("Close"), null, false, false, null);
        draw[0].run();
        sheet[0].show();
        // What became of them: asked only now, by who looks.
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            final List<Reports.Report> sent = new ArrayList<>();
            final List<String[]> ask = new ArrayList<>();
            for (Reports.Report r : reports.all()) {
                if (!r.sent()) continue;
                sent.add(r);
                ask.add(new String[] {r.id, r.key});
            }
            try {
                final Map<String, String[]> states = new ReportSend(site(), BuildConfig.VERSION_NAME).states(ask);
                boolean changed = false;
                for (Reports.Report r : sent) {
                    final String[] now = states.get(r.id);
                    if (now == null || now[0].equals(r.state) && now[1].equals(r.note)) continue;
                    r.state = now[0];
                    r.note = Reports.cut(now[1], 300);
                    reports.save(r);
                    changed = true;
                }
                if (changed) main.post(() -> { if (!activity.isDestroyed()) draw[0].run(); });
            } catch (IOException e) {
                Log.i(TAG, "reports: " + e.getMessage());  // offline: the list shows what was known
            }
        }, "report-states").start();
    }

    private static View row(Activity activity, Reports reports, Reports.Report r, Runnable changed) {
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 12));
        box.setBackground(Ui.box(activity, Ui.CARD, Ui.BORDER, Ui.RADIUS_CARD));
        final LinearLayout head = new LinearLayout(activity);
        head.setGravity(Gravity.CENTER_VERTICAL);
        final TextView name = Ui.text(activity, r.sent() ? r.id : kindName(r.kind), 15, Ui.TEXT);
        name.setTypeface(Ui.MEDIUM);
        head.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final boolean read = "read".equals(r.state), fixed = "fixed".equals(r.state);
        head.addView(Ui.text(activity, !r.sent() ? Tr.t("Not sent yet") : fixed ? Tr.t("Solved") : read ? Tr.t("Read by us") : Tr.t("Sent"), 13,
                !r.sent() ? Ui.PENDING : fixed ? Ui.SUCCESS : read ? Ui.GOLD2 : Ui.SECONDARY));
        box.addView(head);
        final String date = new java.text.SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(new java.util.Date(r.time));
        box.addView(Ui.text(activity, r.sent() ? date + "  ·  " + kindName(r.kind) : date, 12, Ui.MUTED));
        final TextView text = Ui.text(activity, r.text.replaceAll("\\s+", " "), 13, Ui.SECONDARY);
        text.setMaxLines(2);
        text.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(text, Ui.matchWidth(dp(activity, 4)));
        if (!r.note.isEmpty()) box.addView(Ui.text(activity, r.note, 13, Ui.TEXT), Ui.matchWidth(dp(activity, 6)));
        final LinearLayout buttons = new LinearLayout(activity);
        buttons.setGravity(Gravity.END);
        if (r.sent()) {
            buttons.addView(Ui.textButton(activity, Tr.t("Copy Number"), Ui.PLAIN, v -> copy(activity, r.id)));
        } else {
            buttons.addView(Ui.textButton(activity, Tr.t("Delete"), Ui.DANGER, v -> {
                reports.delete(r);
                changed.run();
            }));
            final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            params.leftMargin = dp(activity, 8);
            buttons.addView(Ui.textButton(activity, Tr.t("Send"), Ui.PRIMARY, v -> again(activity, reports, r, changed)), params);
        }
        box.addView(buttons, Ui.matchWidth(dp(activity, 8)));
        return box;
    }

    // --- pieces --------------------------------------------------------------------------------------

    private int dp(float value) { return Ui.dp(activity, value); }
    private static int dp(Context context, float value) { return Ui.dp(context, value); }

    /** Views beside each other, as many as fit, the rest under them. */
    private static final class Wrap extends ViewGroup {
        private final int gap;

        Wrap(Context context, int gap) {
            super(context);
            this.gap = gap;
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            final int width = MeasureSpec.getSize(widthSpec);
            for (int i = 0; i < getChildCount(); ++i) {
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            }
            setMeasuredDimension(width, place(width, false));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) { place(r - l, true); }

        private int place(int width, boolean set) {
            int x = 0, y = 0, high = 0;
            for (int i = 0; i < getChildCount(); ++i) {
                final View v = getChildAt(i);
                final int w = v.getMeasuredWidth(), h = v.getMeasuredHeight();
                if (x > 0 && x + w > width) {
                    x = 0;
                    y += high + gap;
                    high = 0;
                }
                if (set) v.layout(x, y, x + w, y + h);
                x += w + gap;
                high = Math.max(high, h);
            }
            return y + high;
        }
    }
}
