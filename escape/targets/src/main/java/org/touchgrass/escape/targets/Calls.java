package org.touchgrass.escape.targets;

import android.telecom.InCallService;

/** Only here because Android asks for it before the app can become the phone app. No call ever reaches it. */
public class Calls extends InCallService {
}
