package io.leno.music;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Decorative record and stylus for the daily chart mix. */
final class MixArt extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader record=new SweepGradient(0,0,new int[]{0xff183733,0xff53736b,
        0xff102e27,0xff25433a,0xff618076,0xff183733},null);
    private final Shader sky=new LinearGradient(0,0,300,98,0xffe1f4df,0xffa0ddc6,Shader.TileMode.CLAMP);
    MixArt(Context context){super(context);}
    @Override protected void onDraw(Canvas c){
        float scale=getHeight()/102f;
        c.scale(scale,scale);
        float width=getWidth()/scale;
        paint.setShader(sky);
        c.drawRect(0,0,width,102,paint);
        paint.setShader(null);
        paint.setColor(0x55ffffff);
        c.drawCircle(width-73,69,76,paint);
        c.translate(width-73,70);
        paint.setAlpha(255);
        paint.setShader(record);
        c.drawCircle(0,0,58,paint);
        paint.setShader(null);
        paint.setStrokeWidth(.55f);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0x559ab0a4);
        for(int r=24;r<58;r+=3)c.drawCircle(0,0,r,paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xffffce79);
        c.drawCircle(0,0,21,paint);
        paint.setColor(0xffffedbd);
        c.drawCircle(0,0,14,paint);
        paint.setColor(0xff14352d);
        c.drawCircle(0,0,4,paint);
        paint.setColor(0xffeef7e3);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(3);
        c.drawLine(53,-49,49,-12,paint);
        c.drawLine(49,-12,35,5,paint);
        paint.setStrokeWidth(7);
        c.drawLine(38,1,32,8,paint);
        c.drawCircle(53,-49,7,paint);
        paint.setStrokeWidth(1.7f);
        c.drawLine(-66,-38,-66,-26,paint);
        c.drawLine(-72,-32,-60,-32,paint);
        c.drawLine(-78,-17,-78,-11,paint);
        c.drawLine(-81,-14,-75,-14,paint);
    }
}
