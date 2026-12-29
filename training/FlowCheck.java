import java.io.*;
import java.util.*;
import com.opendarts.geometry.Point;
import com.opendarts.vision.GrayFrame;
import com.opendarts.vision.ml.BoardFlow;

/** Compare the two implementations with the same fixed-anchor sequences.
 * The file has 11 frames per anchor, four double-precision corner pairs
 * and a 480x360 byte luminance plane per frame, in big endian order. */
class FlowCheck {
    record Sample(List<Point> corners, GrayFrame frame) {}
    static final List<Sample> samples = new ArrayList<>();
    static final List<BoardFlow.Pose> expected = new ArrayList<>();
    static long run(boolean cached, boolean remember) {
        BoardFlow flow = null;
        long nanos = 0;
        for (int i = 0; i < samples.size(); i++) {
            var s = samples.get(i);
            long start = System.nanoTime();
            if (i%11 == 0) flow = new BoardFlow(s.frame, s.corners, cached);
            var p = flow.track(s.frame);
            nanos += System.nanoTime() - start;
            if (remember) expected.add(p);
            var q = expected.get(i);
            if ((p == null) != (q == null) || (p != null &&
                    (!p.getCorners().equals(q.getCorners()) || !Arrays.equals(p.getView(),q.getView()) ||
                     p.getError() != q.getError() || p.getShift() != q.getShift())))
                throw new AssertionError("Different pose at frame "+i);
        }
        return nanos;
    }
    public static void main(String[] args) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(new FileInputStream(args[0])))) {
            while (in.available()>0) {
                var c = new ArrayList<Point>();
                for (int i=0; i<4; i++) c.add(new Point(in.readDouble(),in.readDouble()));
                var bytes = new byte[480*360];
                in.readFully(bytes);
                samples.add(new Sample(c, new GrayFrame(480,360,bytes)));
            }
        }
        if (samples.isEmpty() || samples.size()%11 != 0) throw new IOException("Incomplete sequences");
        run(false,true);
        run(true,false);
        long[][] values = new long[2][7];
        for (int i=0;i<7;i++) for (int j=0;j<2;j++) {
            int k = (i+j)%2;
            values[k][i]=run(k==1,false);
        }
        System.out.println("identical "+samples.size()+" poses, accepted "+expected.stream().filter(Objects::nonNull).count());
        for (int k=0;k<2;k++) {
            Arrays.sort(values[k]);
            System.out.printf("cached=%b median of 7 average ms/frame %.3f%n",k==1,values[k][3]/1e6/samples.size());
        }
    }
}
