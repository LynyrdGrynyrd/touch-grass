package org.touchgrass.escape.targets;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Icon;
import android.os.Build;

import java.util.Collections;

/** Posts a notification that opens the app, as a bubble when the extra asks for one. */
public final class Poster extends BroadcastReceiver {
    private static final String CHANNEL = "escape";
    private static final String SHORTCUT = "chat";

    @Override
    public void onReceive(Context context, Intent intent) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel =
                new NotificationChannel(CHANNEL, "Escape", NotificationManager.IMPORTANCE_HIGH);
        channel.setSound(null, null);
        boolean bubble = intent.getBooleanExtra("bubble", false);
        if (bubble && Build.VERSION.SDK_INT >= 29) channel.setAllowBubbles(true);
        manager.createNotificationChannel(channel);

        Bitmap picture = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888);
        new Canvas(picture).drawColor(context.getColor(R.color.fill));
        Notification.Builder builder = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setLargeIcon(picture)
                .setColor(context.getColor(R.color.fill))
                .setContentTitle("Escape")
                .setContentText("Open")
                .setAutoCancel(true)
                .setContentIntent(open(context, Screen.class, 1));
        if (bubble && Build.VERSION.SDK_INT >= 29) bubble(context, builder, Icon.createWithBitmap(picture));
        manager.notify(1, builder.build());
    }

    private static PendingIntent open(Context context, Class<?> screen, int request) {
        Intent intent = new Intent(context, screen).setAction(Intent.ACTION_VIEW)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        // Bubbles need a mutable intent from API 31: the system fills in the launch bounds.
        int mutable = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        return PendingIntent.getActivity(context, request, intent, PendingIntent.FLAG_UPDATE_CURRENT | mutable);
    }

    private static void bubble(Context context, Notification.Builder builder, Icon icon) {
        Person person = new Person.Builder().setName("Escape").setIcon(icon).setImportant(true).build();
        PendingIntent content = open(context, BubbleScreen.class, 2);
        Notification.BubbleMetadata.Builder metadata;
        if (Build.VERSION.SDK_INT >= 30) {
            ShortcutInfo shortcut = new ShortcutInfo.Builder(context, SHORTCUT)
                    .setShortLabel("Escape").setLongLived(true).setIcon(icon).setPerson(person)
                    .setIntent(new Intent(Intent.ACTION_VIEW).setClass(context, Screen.class))
                    .build();
            context.getSystemService(ShortcutManager.class)
                    .setDynamicShortcuts(Collections.singletonList(shortcut));
            builder.setShortcutId(SHORTCUT);
            metadata = new Notification.BubbleMetadata.Builder(content, icon);
        } else {
            metadata = new Notification.BubbleMetadata.Builder().setIntent(content).setIcon(icon);
        }
        builder.setBubbleMetadata(metadata.setDesiredHeight(600).build())
                .setCategory(Notification.CATEGORY_MESSAGE)
                .addPerson(person)
                .setStyle(new Notification.MessagingStyle(person)
                        .addMessage("Open", System.currentTimeMillis(), person));
    }
}
