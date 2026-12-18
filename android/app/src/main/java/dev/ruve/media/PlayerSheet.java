package dev.ruve.media;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class PlayerSheet {
    static final int TEXT=RuveTheme.TEXT,MUTED=RuveTheme.MUTED,PRIMARY=RuveTheme.PRIMARY,DANGER=RuveTheme.DANGER;
    private final Activity owner;
    private final Dialog dialog;
    private final FrameLayout frame;
    private final LinearLayout content,actions;
    private final TextView heading;
    private final int primary;
    private Runnable closed;

    PlayerSheet(Activity owner,String title,int tint,View origin){
        this.owner=owner;
        primary=Color.rgb(180+Color.red(tint)*75/255,182+Color.green(tint)*73/255,190+Color.blue(tint)*65/255);
        dialog=new Dialog(owner,android.R.style.Theme_Material_Dialog_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);dialog.setTitle(title);
        frame=new FrameLayout(owner){
            @Override protected void onMeasure(int width,int height){
                int offered=MeasureSpec.getMode(height)==MeasureSpec.UNSPECIFIED?-1:MeasureSpec.getSize(height);
                int max=ViewportRules.sheetHeight(offered,owner.getResources().getDisplayMetrics().heightPixels,owner.getResources().getDisplayMetrics().density);
                FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)getChildAt(0).getLayoutParams();
                int usable=MeasureSpec.getMode(width)==MeasureSpec.UNSPECIFIED?dp(520):Math.max(0,MeasureSpec.getSize(width)-getPaddingLeft()-getPaddingRight());
                p.width=Math.min(dp(520),usable);
                super.onMeasure(width,MeasureSpec.makeMeasureSpec(max,MeasureSpec.AT_MOST));
            }
        };
        frame.setPadding(dp(10),0,dp(10),dp(9));
        ScrollView scroll=new ScrollView(owner);
        scroll.setFillViewport(false);scroll.setClipToOutline(true);
        LinearLayout panel=column();panel.setPadding(dp(16),dp(12),dp(16),dp(12));
        GradientDrawable bg=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.rgb(24+Color.red(tint)/13,24+Color.green(tint)/13,26+Color.blue(tint)/13),RuveTheme.SHEET});
        bg.setCornerRadius(dp(RuveTheme.SHEET_RADIUS));scroll.setBackground(bg);
        scroll.addView(panel,new ScrollView.LayoutParams(-1,-2));
        frame.addView(scroll,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL));
        View handle=new View(owner);handle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        handle.setBackground(surface(0xff575963,4));
        LinearLayout.LayoutParams grip=new LinearLayout.LayoutParams(dp(33),dp(4));
        grip.gravity=Gravity.CENTER_HORIZONTAL;grip.bottomMargin=dp(12);panel.addView(handle,grip);
        heading=RuveTheme.text(owner,title,22,TEXT,true);heading.setFocusableInTouchMode(true);
        if(Build.VERSION.SDK_INT>=28){heading.setAccessibilityHeading(true);panel.setAccessibilityPaneTitle(title);}
        panel.addView(heading,new LinearLayout.LayoutParams(-1,-2));
        content=column();content.setPadding(0,dp(4),0,dp(6));panel.addView(content);
        actions=column();panel.addView(actions,new LinearLayout.LayoutParams(-1,-2));
        if(Build.VERSION.SDK_INT>=30)frame.setOnApplyWindowInsetsListener((v,in)->{
            android.graphics.Insets bars=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            android.graphics.Insets ime=in.getInsets(WindowInsets.Type.ime());
            frame.setPadding(dp(10)+bars.left,bars.top,dp(10)+bars.right,dp(9)+ViewportRules.bottomInset(bars.bottom,ime.bottom));
            return in;
        });
        dialog.setContentView(frame);
        dialog.setOnDismissListener(d->{
            if(closed!=null)closed.run();
            if(origin!=null&&origin.isShown())origin.post(()->{if(origin.isShown())origin.requestFocus();});
        });
    }
    private int dp(float n){return RuveTheme.dp(owner,n);}
    private LinearLayout column(){LinearLayout l=new LinearLayout(owner);l.setOrientation(LinearLayout.VERTICAL);return l;}
    GradientDrawable surface(int color,int radius){return RuveTheme.rounded(owner,color,radius);}
    TextView label(String value,int size,int color){return RuveTheme.text(owner,value,size,color,false);}
    LinearLayout card(){
        LinearLayout l=column();l.setPadding(dp(12),dp(10),dp(12),dp(10));l.setBackground(surface(RuveTheme.SURFACE,RuveTheme.RADIUS));return l;
    }
    void block(View v){
        LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(-1,-2);l.topMargin=dp(8);content.addView(v,l);
    }
    void action(String title,int tone,Runnable click){
        LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(-1,-2);l.topMargin=dp(8);
        actions.addView(RuveTheme.button(owner,title,tone,primary,click),l);
    }
    void show(){
        Window w=dialog.getWindow();
        if(w!=null){
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(.58f);
            if(Build.VERSION.SDK_INT>=30)w.setDecorFitsSystemWindows(false);
        }
        dialog.show();
        if(w!=null)w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        frame.requestApplyInsets();heading.requestFocus();
    }
    void onClosed(Runnable callback){closed=callback;}
    void dismiss(){dialog.dismiss();}
}
