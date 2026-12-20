package com.jjoe64.graphview;
import com.jjoe64.graphview.series.DataPoint;
import com.jjoe64.graphview.series.LineGraphSeries;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=31)
public class GraphViewCompatibilityTest {
    @Test public void rollingSeriesKeepsLatestSamples() {
        LineGraphSeries<DataPoint> line = new LineGraphSeries<>();
        for(int i=0;i<2205;i++) line.appendData(new DataPoint(i, i%100), false, 2200);
        assertEquals(5.0, line.getLowestValueX(), 0);
        assertEquals(2204.0, line.getHighestValueX(), 0);
    }
    @Test public void viewportPreservesManualTimeRange() {
        GraphView g = new GraphView(RuntimeEnvironment.getApplication());
        g.getViewport().setXAxisBoundsManual(true);
        g.getViewport().setYAxisBoundsManual(true);
        g.getViewport().setMinX(78000);
        g.getViewport().setMaxX(100000);
        g.getViewport().setMinY(0);
        g.getViewport().setMaxY(100);
        assertEquals(78000, g.getViewport().getMinX(false),0);
        assertEquals(100000, g.getViewport().getMaxX(false),0);
        assertEquals(100, g.getViewport().getMaxY(false),0);
    }
    @Test public void resetDataPreservesNewRange() {
        LineGraphSeries<DataPoint> line = new LineGraphSeries<>(new DataPoint[]{new DataPoint(1,9),new DataPoint(2,8)});
        line.resetData(new DataPoint[]{new DataPoint(3,4),new DataPoint(4,5)});
        assertEquals(3,line.getLowestValueX(),0);
        assertEquals(5,line.getHighestValueY(),0);
    }
    @Test public void attachesLineSeriesToGraph() {
        GraphView g = new GraphView(RuntimeEnvironment.getApplication());
        LineGraphSeries<DataPoint> line = new LineGraphSeries<>();
        line.setDrawDataPoints(false);
        g.addSeries(line);
        line.appendData(new DataPoint(1,30),false,2200);
        assertSame(line,g.getSeries().get(0));
        assertEquals(30,line.getHighestValueY(),0);
    }
}
