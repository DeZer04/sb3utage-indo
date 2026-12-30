package io.github.dezer04.sb3utage;

import android.app.Activity;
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
        final String id = ModLinks.id(link == null ? null : link.getPath());
        final String comments = link == null ? null : ModLinks.comments(link.getScheme(), link.getHost(), link.getPath(), link.getFragment());
        if (comments != null && inBrowser(comments)) {
            finish();  // nothing of the app is needed for it, a running game neither
            return;
        }
        if (LauncherActivity.gameRuns(this)) {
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

    /** The comments are on the site only. This address isn't one of the app's (the manifest takes /m/), so it doesn't come back here. */
    private boolean inBrowser(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (android.content.ActivityNotFoundException e) {
            return false;  // no browser: the mod's page in the app, at least
        }
    }
}
