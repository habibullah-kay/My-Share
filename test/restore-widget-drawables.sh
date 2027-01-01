#!/bin/sh
# Restores the PNG drawables the widget layouts reference.
# The v1.1.0 source drop shipped the layouts but not the generated PNGs,
# so AAPT failed with "resource drawable/widget_wave_dim not found".
# Each replacement is a vector drawable with the name the layout expects.
set -e
cd "$(dirname "$0")/../app/src/main/res/drawable"

w() { # name content
  printf '%s\n' "$2" > "$1.xml"
}

V='<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">'

# --- widget_music.xml -------------------------------------------------------
w bg_widget_card_png '<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">
    <solid android:color="#FFFFFF" />
    <corners android:radius="24dp" />
</shape>'

w widget_cover_default '<?xml version="1.0" encoding="utf-8"?>
<layer-list xmlns:android="http://schemas.android.com/apk/res/android">
    <item>
        <shape android:shape="rectangle">
            <solid android:color="#EFE7E3" />
            <corners android:radius="12dp" />
        </shape>
    </item>
    <item android:gravity="center" android:width="40dp" android:height="40dp">
        <vector android:width="40dp" android:height="40dp" android:viewportWidth="24" android:viewportHeight="24">
            <path android:fillColor="#F98D73" android:pathData="M9,3v10.6A3.4,3.4 0,0 0,7.5 13.4c-1.9,0 -3.5,1.2 -3.5,2.8s1.6,2.8 3.5,2.8 3.5,-1.2 3.5,-2.8V7h6V3z"/>
        </vector>
    </item>
</layer-list>'

w widget_eq_paused '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#F98D73" android:pathData="M5,13h2v6H5zM9,9h2v10H9zM13,11h2v8h-2zM17,6h2v13h-2z"/>
</vector>'

w ic_widget_prev_ink_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#351A12" android:pathData="M18,6l-8,6 8,6zM5.5,6H8v12H5.5z"/>
</vector>'

w ic_widget_play_white_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#FFFFFF" android:pathData="M8,5v14l11,-7z"/>
</vector>'

w ic_widget_next_ink_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#351A12" android:pathData="M6,6l8,6-8,6zM16,6h2.5v12H16z"/>
</vector>'

w bg_widget_play_png '<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="oval">
    <solid android:color="#E96F52" />
</shape>'

# --- widget_music_glow.xml --------------------------------------------------
w bg_widget_glow_png '<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">
    <corners android:radius="28dp" />
    <gradient android:angle="270" android:startColor="#2A1712" android:endColor="#120A08" />
</shape>'

w ic_widget_heart_white_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#00000000" android:strokeColor="#FFFFFF" android:strokeWidth="1.8" android:pathData="M12,20.5C7,16.5 3.5,13.3 3.5,9.6 3.5,6.9 5.6,5 8,5c1.7,0 3.2,0.9 4,2.3C12.8,5.9 14.3,5 16,5c2.4,0 4.5,1.9 4.5,4.6 0,3.7-3.5,6.9-8.5,10.9z"/>
</vector>'

w ic_widget_shuffle_dim_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#00000000" android:strokeColor="#8C7B74" android:strokeWidth="1.7" android:strokeLineCap="round" android:pathData="M17,4l3,3-3,3M17,14l3,3-3,3M4,7h4l8,10h4M4,17h4l2.5,-3"/>
</vector>'

w ic_widget_repeat_dim_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#00000000" android:strokeColor="#8C7B74" android:strokeWidth="1.7" android:strokeLineCap="round" android:pathData="M7,4h8l3,3M18,17H7l-3,-3M18,4v3M6,20.5V17"/>
</vector>'

w ic_widget_prev_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#FFFFFF" android:pathData="M18,6l-8,6 8,6zM5.5,6H8v12H5.5z"/>
</vector>'

w ic_widget_next_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#FFFFFF" android:pathData="M6,6l8,6-8,6zM16,6h2.5v12H16z"/>
</vector>'

w ic_widget_play_coral_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#E96F52" android:pathData="M8,5v14l11,-7z"/>
</vector>'

w bg_widget_play_white_png '<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="oval">
    <solid android:color="#FFFFFF" />
</shape>'

# --- layout-night ----------------------------------------------------------
w bg_widget_card_dark_png '<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">
    <solid android:color="#1E1613" />
    <corners android:radius="24dp" />
</shape>'

# --- widget_wave_progress.xml ----------------------------------------------
w widget_wave_dim '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#5C4A44" android:pathData="M2,10h1.4v4H2zM5,8h1.4v8H5zM8,6h1.4v12H8zM11,9h1.4v6h-1.4zM14,5h1.4v14H14zM17,8h1.4v8h-1.4zM20,10h1.4v4H20z"/>
</vector>'

w widget_wave_coral '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#F98D73" android:pathData="M2,10h1.4v4H2zM5,8h1.4v8H5zM8,6h1.4v12H8zM11,9h1.4v6h-1.4zM14,5h1.4v14H14zM17,8h1.4v8h-1.4zM20,10h1.4v4H20z"/>
</vector>'

# --- appwidget previewImage -------------------------------------------------
w widget_preview '<?xml version="1.0" encoding="utf-8"?>
<layer-list xmlns:android="http://schemas.android.com/apk/res/android">
    <item>
        <shape android:shape="rectangle">
            <solid android:color="#FFFFFF" />
            <corners android:radius="24dp" />
        </shape>
    </item>
    <item android:gravity="center" android:width="72dp" android:height="72dp">
        <vector android:width="72dp" android:height="72dp" android:viewportWidth="24" android:viewportHeight="24">
            <path android:fillColor="#EFE7E3" android:pathData="M0,0h24v24H0z"/>
            <path android:fillColor="#F98D73" android:pathData="M9,3v10.6A3.4,3.4 0,0 0,7.5 13.4c-1.9,0 -3.5,1.2 -3.5,2.8s1.6,2.8 3.5,2.8 3.5,-1.2 3.5,-2.8V7h6V3z"/>
        </vector>
    </item>
</layer-list>'

w widget_glow_preview '<?xml version="1.0" encoding="utf-8"?>
<layer-list xmlns:android="http://schemas.android.com/apk/res/android">
    <item>
        <shape android:shape="rectangle">
            <solid android:color="#120A08" />
            <corners android:radius="28dp" />
        </shape>
    </item>
    <item android:gravity="center" android:width="72dp" android:height="72dp">
        <vector android:width="72dp" android:height="72dp" android:viewportWidth="24" android:viewportHeight="24">
            <path android:fillColor="#2A1712" android:pathData="M0,0h24v24H0z"/>
            <path android:fillColor="#F98D73" android:pathData="M8,5v14l11,-7z"/>
        </vector>
    </item>
</layer-list>'

echo "restored $(ls *_png.xml widget_wave_dim.xml widget_wave_coral.xml widget_cover_default.xml widget_eq_paused.xml widget_preview.xml widget_glow_preview.xml 2>/dev/null | wc -l) drawables in res/drawable"
# --- referenced from Kotlin (MusicWidget*Provider.kt) -----------------------
w ic_widget_pause_white_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#FFFFFF" android:pathData="M6,5h4v14H6zM14,5h4v14h-4z"/>
</vector>'

w ic_widget_pause_coral_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#E96F52" android:pathData="M6,5h4v14H6zM14,5h4v14h-4z"/>
</vector>'

w ic_widget_shuffle_coral_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#00000000" android:strokeColor="#F98D73" android:strokeWidth="1.7" android:strokeLineCap="round" android:pathData="M17,4l3,3-3,3M17,14l3,3-3,3M4,7h4l8,10h4M4,17h4l2.5,-3"/>
</vector>'

w ic_widget_repeat_coral_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#00000000" android:strokeColor="#F98D73" android:strokeWidth="1.7" android:strokeLineCap="round" android:pathData="M7,4h8l3,3M18,17H7l-3,-3M18,4v3M6,20.5V17"/>
</vector>'

w ic_widget_heart_coral_png '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#F98D73" android:pathData="M12,20.5C7,16.5 3.5,13.3 3.5,9.6 3.5,6.9 5.6,5 8,5c1.7,0 3.2,0.9 4,2.3C12.8,5.9 14.3,5 16,5c2.4,0 4.5,1.9 4.5,4.6 0,3.7-3.5,6.9-8.5,10.9z"/>
</vector>'

w widget_eq_playing '<?xml version="1.0" encoding="utf-8"?>
'"$V"'
    <path android:fillColor="#F98D73" android:pathData="M4,11h2v6H4zM8,7h2v10H8zM12,9h2v8h-2zM16,5h2v13h-2zM20,10h2v6h-2z"/>
</vector>'
