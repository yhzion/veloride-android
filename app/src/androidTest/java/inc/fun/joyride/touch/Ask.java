package inc.fun.joyride.touch;

import android.app.Activity;
import android.os.Bundle;

/** Another app that asks for a permission as soon as it is shown. */
public class Ask extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, 1);
    }
}
