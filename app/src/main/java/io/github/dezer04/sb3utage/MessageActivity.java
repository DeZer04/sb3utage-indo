package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * What a message's notification opens: the messages alone, in a window over whatever was on the screen. The launcher isn't started
 * for it, since a paused game may wait in the background; "Open SB3Utage" does what the app's icon does.
 */
public final class MessageActivity extends Activity {
    static final String EXTRA_ID = "message";
    private MessageCenter messages;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Tr.init(this);
        messages = new MessageCenter(this);
        final Intent app = getPackageManager().getLaunchIntentForPackage(getPackageName());
        messages.inbox(getIntent().getStringExtra(EXTRA_ID))
                .action(Tr.t("Open SB3Utage"), null, true, false, app == null ? null : () -> startActivity(app))
                .action(Tr.t("Close"), null, false, false, null)
                .onDismiss(this::finish).show();
    }
}
