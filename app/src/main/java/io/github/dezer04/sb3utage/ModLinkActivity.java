package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

/**
 * A mod's share link (https://basaraserver.ai.id/m/its-id, server/modlib/FORMAT.md "Share links") tapped in a chat or
 * a browser: the launcher opens at that mod in the Library. Nothing of its own shows. The site's assetlinks.json names
 * this app, so Android 12 and newer open the link here without asking.
 */
public final class ModLinkActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Uri link = getIntent() == null ? null : getIntent().getData();
        final String id = ModLibrary.sharedId(link == null ? null : link.getPath());
        if (gameRuns()) {
            // The launcher would end it (its Mods page works on the files the game reads): the player decides.
            Tr.init(this);
            Toast.makeText(this, Tr.t("The game is running. Leave the game first, then open the link again."), Toast.LENGTH_LONG).show();
        } else {
            final Intent open = new Intent(this, LauncherActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (id != null) open.putExtra(LauncherActivity.EXTRA_ACTION, LauncherActivity.ACTION_MOD).putExtra(LauncherActivity.EXTRA_MOD, id);
            startActivity(open);
        }
        finish();
    }

    private boolean gameRuns() {
        final ActivityManager am = getSystemService(ActivityManager.class);
        if (am == null || am.getRunningAppProcesses() == null) return false;
        for (ActivityManager.RunningAppProcessInfo info : am.getRunningAppProcesses()) {
            if ((getPackageName() + ":game").equals(info.processName)) return LauncherActivity.gameTaskAlive(am);
        }
        return false;
    }
}
