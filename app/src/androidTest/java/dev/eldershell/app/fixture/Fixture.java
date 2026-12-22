package dev.eldershell.app.fixture;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * The app the home page's app button opens in AppOpenDeviceTest. It runs in the test APK's own process, which has no
 * Kotlin runtime: plain Java with framework classes only.
 */
public final class Fixture {
    public static final String PACKAGE = "dev.eldershell.app.test";
    /** Posts a MessagingStyle notification: extras "id" (int), "tag" and "shortcut" (optional strings). */
    public static final String ACTION_MESSAGE = "dev.eldershell.app.fixture.MESSAGE";
    /** Posts an ongoing call notification (category call). */
    public static final String ACTION_CALL = "dev.eldershell.app.fixture.CALL";
    /** Removes every notification and finishes every screen of the fixture. */
    public static final String ACTION_CLEAR = "dev.eldershell.app.fixture.CLEAR";

    /** For Start: started with FLAG_ACTIVITY_CLEAR_TASK, it clears the fixture's task, also screens of a dead process. */
    public static final String EXTRA_FINISH = "finish";

    private static final String CHANNEL = "fixture";
    private static final List<Activity> LIVE = new ArrayList<>();

    private Fixture() {
    }

    /** A screen that names itself; registered so that ACTION_CLEAR can finish it. Main thread only. */
    public abstract static class Screen extends Activity {
        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            TextView text = new TextView(this);
            text.setText(getClass().getSimpleName());
            setContentView(text);
            LIVE.add(this);
        }

        @Override
        protected void onDestroy() {
            LIVE.remove(this);
            super.onDestroy();
        }
    }

    /** The launcher entry: the app's start screen. With the extra "finish" it removes its task at once. */
    public static final class Start extends Screen {
        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            if (getIntent().getBooleanExtra(EXTRA_FINISH, false)) finishAndRemoveTask();
        }
    }

    /** A screen further in, left open before ElderShell is used again. */
    public static final class Deeper extends Screen {
    }

    /** What a message notification opens. */
    public static final class Chat extends Screen {
    }

    public static final class Notifier extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            manager.createNotificationChannel(
                new NotificationChannel(CHANNEL, "Fixture", NotificationManager.IMPORTANCE_DEFAULT));
            String action = intent.getAction();
            if (ACTION_CLEAR.equals(action)) {
                manager.cancelAll();
                for (Activity screen : new ArrayList<>(LIVE)) screen.finish();
                return;
            }
            int id = intent.getIntExtra("id", 1);
            Notification.Builder builder = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.sym_def_app_icon);
            if (ACTION_CALL.equals(action)) {
                builder.setCategory(Notification.CATEGORY_CALL).setOngoing(true).setContentTitle("Call");
            } else if (ACTION_MESSAGE.equals(action)) {
                Person me = new Person.Builder().setName("Me").build();
                Person sender = new Person.Builder().setName("Sender " + id).build();
                builder.setCategory(Notification.CATEGORY_MESSAGE)
                    .setStyle(new Notification.MessagingStyle(me).addMessage("Hello", System.currentTimeMillis(), sender));
                String shortcut = intent.getStringExtra("shortcut");
                if (shortcut != null) builder.setShortcutId(shortcut);
                Intent open = new Intent(context, Chat.class).setAction("dev.eldershell.app.fixture.CHAT_" + id);
                builder.setContentIntent(PendingIntent.getActivity(
                    context, id, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            } else {
                return;
            }
            manager.notify(intent.getStringExtra("tag"), id, builder.build());
        }
    }
}
