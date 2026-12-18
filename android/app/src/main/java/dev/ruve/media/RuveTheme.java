package dev.ruve.media;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

final class RuveTheme {
    static final int BLACK=0xff000000,CARD=0xff121212,SURFACE=0xff232427,SHEET=0xff161619,TEXT=0xfff5f7fa,MUTED=0xffc0c4cd;
    static final int DANGER_TEXT=0xffffb1a9,DANGER_BG=0xff35252a,ACTIVE=0xff29463c,ACTIVE_TEXT=0xffddf3e5;
    static final int PRIMARY=0,SECONDARY=1,DANGER=2,OUTLINED=3,TOUCH=48,RADIUS=12,SHEET_RADIUS=23;
    private static final int FOCUS=0xffc8e1ff;
    private RuveTheme(){}
    static int dp(Context c,float value){return Math.round(value*c.getResources().getDisplayMetrics().density);}
    static GradientDrawable rounded(Context c,int color,int radius){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(c,radius));return d;
    }
    static GradientDrawable focus(Context c,int color,int radius,int outline){
        GradientDrawable d=rounded(c,color,radius);d.setStroke(dp(c,2),outline);return d;
    }
    static TextView text(Context c,String value,int size,int color,boolean bold){
        TextView v=new TextView(c);v.setText(value);v.setTextSize(size);v.setTextColor(color);
        if(bold)v.setTypeface(null,Typeface.BOLD);return v;
    }
    static Button button(Context c,String title,int tone,int accent,Runnable tap){
        return button(c,title,tone,accent,tap,true);
    }
    static Button button(Context c,String title,int tone,int accent,Runnable tap,boolean compact){
        Button b=new Button(c);b.setText(title);b.setTextSize(compact?14:15);b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(false);b.setHorizontallyScrolling(false);b.setEllipsize(null);b.setMaxLines(Integer.MAX_VALUE);
        b.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        b.setMinWidth(0);b.setMinimumWidth(0);
        b.setMinHeight(dp(c,TOUCH));b.setMinimumHeight(dp(c,TOUCH));
        int base=tone==PRIMARY?accent:tone==DANGER?DANGER_BG:tone==OUTLINED?CARD:SURFACE;
        int ink=tone==PRIMARY?0xff16171b:tone==DANGER?DANGER_TEXT:TEXT;
        int outline=tone==PRIMARY?0xff4c6483:FOCUS;
        b.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{android.R.attr.state_selected},new int[]{}},
            new int[]{0xffa2a7b0,ACTIVE_TEXT,ink}));
        StateListDrawable d=new StateListDrawable();
        d.addState(new int[]{-android.R.attr.state_enabled},tone==OUTLINED?focus(c,CARD,RADIUS,0xff3b3f49):rounded(c,0xff1c1d20,RADIUS));
        d.addState(new int[]{android.R.attr.state_focused,android.R.attr.state_selected},focus(c,ACTIVE,RADIUS,FOCUS));
        d.addState(new int[]{android.R.attr.state_focused},focus(c,base,RADIUS,outline));
        d.addState(new int[]{android.R.attr.state_selected},rounded(c,ACTIVE,RADIUS));
        d.addState(new int[]{},tone==OUTLINED?focus(c,base,RADIUS,0xff666d7c):rounded(c,base,RADIUS));
        b.setBackgroundTintList(null);android.graphics.drawable.Drawable background=new RippleDrawable(ColorStateList.valueOf(tone==PRIMARY?0x30000000:0x30ffffff),d,null);
        b.setBackground(compact?new android.graphics.drawable.InsetDrawable(background,dp(c,3),dp(c,4),dp(c,3),dp(c,4)):background);
        int px=dp(c,compact?12:14),py=dp(c,compact?8:10);
        b.setPadding(px,py,px,py);
        b.setOnClickListener(v->tap.run());return b;
    }
    static void field(EditText view){
        Context c=view.getContext();view.setTextColor(TEXT);view.setHintTextColor(MUTED);
        view.setTextSize(15);view.setMinimumHeight(dp(c,TOUCH));
        view.setPadding(dp(c,12),dp(c,7),dp(c,12),dp(c,7));
        StateListDrawable d=new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_focused},focus(c,SURFACE,RADIUS,FOCUS));
        d.addState(new int[]{},rounded(c,SURFACE,RADIUS));
        view.setBackgroundTintList(null);view.setBackground(d);
    }
}
