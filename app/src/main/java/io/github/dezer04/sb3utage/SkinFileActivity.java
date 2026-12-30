package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

/**
 * A shared touch skin ("its name.sb3uskin.zip", TouchSkinFile) tapped in a chat or a file manager: the launcher opens and
 * asks about it. The manifest only takes files of that name, so the app is not offered for every .zip. Nothing of its own
 * shows, and the file is only read by TouchSkins.receive, which trusts none of it.
 */
public final class SkinFileActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Uri file = getIntent() == null ? null : getIntent().getData();
        Tr.init(this);
        if (file == null || !"content".equals(file.getScheme())) {
            Toast.makeText(this, Tr.t("The file could not be opened."), Toast.LENGTH_LONG).show();
        } else if (LauncherActivity.gameRuns(this)) {
            Toast.makeText(this, Tr.t("The game is running. In its menu: Controls > Button Skin > Import a Skin."), Toast.LENGTH_LONG).show();
        } else {
            startActivity(new Intent(this, LauncherActivity.class).setData(file)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(LauncherActivity.EXTRA_ACTION, LauncherActivity.ACTION_SKIN));
        }
        finish();
    }
}
