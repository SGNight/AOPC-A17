/*
 * The marker receiver of the port's wallpaper provider.
 *
 * The picker asks the package manager which apps answer
 * com.android.launcher3.action.PARTNER_CUSTOMIZATION, and then reads the
 * wallpapers out of the first system app among them. The receiver itself does
 * nothing: it is the marker, the resources are the payload.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package com.aopc.wallpapers;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class PartnerReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        // The picker only wants to know which app carries the wallpapers.
    }
}
