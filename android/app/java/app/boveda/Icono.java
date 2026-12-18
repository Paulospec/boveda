package app.boveda;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * Íconos dibujados con líneas, sin imágenes ni librerías.
 * Cada uno se dibuja en una cuadrícula de 24 × 24 y se agranda al tamaño que haga falta.
 */
public class Icono extends Drawable {
    public static final String CANDADO = "candado", OJO = "ojo", OJO_NO = "ojo_no", COPIAR = "copiar",
            BUSCAR = "buscar", MAS = "mas", ATRAS = "atras", MENU = "menu", HUELLA = "huella",
            LAPIZ = "lapiz", BASURA = "basura", ESCUDO = "escudo";

    private final String nombre;
    private final Paint linea = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint relleno = new Paint(Paint.ANTI_ALIAS_FLAG);

    public Icono(String nombre, int color) {
        this.nombre = nombre;
        linea.setStyle(Paint.Style.STROKE);
        linea.setStrokeWidth(2f);
        linea.setStrokeCap(Paint.Cap.ROUND);
        linea.setStrokeJoin(Paint.Join.ROUND);
        linea.setColor(color);
        relleno.setStyle(Paint.Style.FILL);
        relleno.setColor(color);
    }

    @Override
    public void draw(Canvas c) {
        float lado = Math.min(getBounds().width(), getBounds().height());
        c.save();
        c.translate(getBounds().left + (getBounds().width() - lado) / 2f, getBounds().top + (getBounds().height() - lado) / 2f);
        c.scale(lado / 24f, lado / 24f);
        Path p = new Path();
        switch (nombre) {
            case CANDADO:
                c.drawRoundRect(new RectF(5, 11, 19, 21), 2.5f, 2.5f, linea);
                p.moveTo(8, 11);
                p.lineTo(8, 7.5f);
                p.arcTo(new RectF(8, 3.5f, 16, 11.5f), 180, 180);
                p.lineTo(16, 11);
                c.drawPath(p, linea);
                c.drawCircle(12, 16, 1.4f, relleno);
                break;
            case ESCUDO:
                p.moveTo(12, 2.5f);
                p.lineTo(20, 5.5f);
                p.lineTo(20, 11);
                p.cubicTo(20, 16, 16.5f, 19.5f, 12, 21.5f);
                p.cubicTo(7.5f, 19.5f, 4, 16, 4, 11);
                p.lineTo(4, 5.5f);
                p.close();
                c.drawPath(p, linea);
                c.drawRoundRect(new RectF(9, 11, 15, 16), 1, 1, relleno);
                Path arco = new Path();
                arco.moveTo(10.2f, 11);
                arco.lineTo(10.2f, 9.6f);
                arco.arcTo(new RectF(10.2f, 7.8f, 13.8f, 11.4f), 180, 180);
                arco.lineTo(13.8f, 11);
                Paint fina = new Paint(linea);
                fina.setStrokeWidth(1.4f);
                c.drawPath(arco, fina);
                break;
            case OJO:
            case OJO_NO:
                p.moveTo(2, 12);
                p.quadTo(12, 2.5f, 22, 12);
                p.quadTo(12, 21.5f, 2, 12);
                p.close();
                c.drawPath(p, linea);
                c.drawCircle(12, 12, 3, linea);
                if (OJO_NO.equals(nombre)) c.drawLine(4, 4, 20, 20, linea);
                break;
            case COPIAR:
                c.drawRoundRect(new RectF(9, 9, 20, 20), 2.5f, 2.5f, linea);
                p.moveTo(5, 15);
                p.lineTo(4.5f, 15);
                p.lineTo(4.5f, 4.5f);
                p.lineTo(15, 4.5f);
                p.lineTo(15, 5);
                c.drawPath(p, linea);
                break;
            case BUSCAR:
                c.drawCircle(11, 11, 6.5f, linea);
                c.drawLine(16, 16, 20.5f, 20.5f, linea);
                break;
            case MAS:
                c.drawLine(12, 5, 12, 19, linea);
                c.drawLine(5, 12, 19, 12, linea);
                break;
            case ATRAS:
                c.drawLine(19, 12, 5, 12, linea);
                p.moveTo(11, 6);
                p.lineTo(5, 12);
                p.lineTo(11, 18);
                c.drawPath(p, linea);
                break;
            case MENU:
                c.drawCircle(12, 5, 1.7f, relleno);
                c.drawCircle(12, 12, 1.7f, relleno);
                c.drawCircle(12, 19, 1.7f, relleno);
                break;
            case HUELLA:
                // Arcos uno dentro de otro, como las líneas de una huella.
                p.addArc(new RectF(3, 3, 21, 21), 200, 140);
                p.addArc(new RectF(6, 6, 18, 18), 180, 200);
                p.addArc(new RectF(9, 9, 15, 15), 150, 250);
                c.drawPath(p, linea);
                c.drawLine(12, 12, 12, 21, linea);
                c.drawLine(6, 12.5f, 7, 18, linea);
                break;
            case LAPIZ:
                p.moveTo(4, 20);
                p.lineTo(4.5f, 16);
                p.lineTo(15.5f, 5);
                p.lineTo(19, 8.5f);
                p.lineTo(8, 19.5f);
                p.close();
                c.drawPath(p, linea);
                c.drawLine(13.5f, 7, 17, 10.5f, linea);
                break;
            case BASURA:
                c.drawLine(4, 7, 20, 7, linea);
                p.moveTo(6, 7);
                p.lineTo(7, 20);
                p.lineTo(17, 20);
                p.lineTo(18, 7);
                p.moveTo(9, 7);
                p.lineTo(9, 4);
                p.lineTo(15, 4);
                p.lineTo(15, 7);
                c.drawPath(p, linea);
                break;
            default:
                break;
        }
        c.restore();
    }

    @Override
    public void setAlpha(int alfa) {
        linea.setAlpha(alfa);
        relleno.setAlpha(alfa);
    }

    @Override
    public void setColorFilter(ColorFilter filtro) {
        linea.setColorFilter(filtro);
        relleno.setColorFilter(filtro);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
