package uk.cpjsmith.ponypaper;

import android.os.Bundle;

public class DreamClockPreferencesFragment extends PonyPreferenceFragment {
    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.pref_dream_clock, rootKey);
    }

    @Override
    public void onStart() {
        super.onStart();
        settings().bindDreamClockPreferences(this);
    }

    @Override
    public void onResume() {
        super.onResume();
        settings().setTitle(R.string.pref_dream_clock_layout_title);
    }
}
