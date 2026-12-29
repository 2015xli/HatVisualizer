package com.example.hatviz;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent != null
                && Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            context.startForegroundService(
                    new Intent(context, VisualizerService.class).putExtra("boot", true));
        }
    }
}
