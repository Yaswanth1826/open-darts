import com.opendarts.geometry.BoardGeometry;
import com.opendarts.geometry.Point;
import com.opendarts.ui.camera.ShaftContact;
import com.opendarts.ui.camera.VideoArrival;
import com.opendarts.vision.ml.*;
import java.io.*;
import java.nio.*;
import java.util.*;

/** Receive reviewed flat images and TFLite outputs on stdin. All gates and decoding are production Kotlin. */
class Auto4Replay {
    static final double SCALE = 640 * .37628 / 170;

    static Point pixel(Point p) {
        return new Point(320 + SCALE*p.getX(), 320 - SCALE*p.getY());
    }

    static FrameDetections image(DataInputStream input, List<RememberedDart> old) throws IOException {
        var grey = input.readNBytes(640*640);
        var rgb = new byte[grey.length*3];
        for (int i=0; i<rgb.length; i++) rgb[i] = grey[i/3];
        var corners = BoardGeometry.INSTANCE.getMODEL_CALIBRATION_POINTS().stream().map(Auto4Replay::pixel).toList();
        var tips = old.stream().map(it -> pixel(it.getBoard())).toList();
        return new FrameDetections(corners, tips, List.of(), true, List.of(), new ColorFrame(640,640,rgb), null);
    }

    public static void main(String[] args) throws IOException {
        var input = new DataInputStream(new BufferedInputStream(System.in));
        int count;
        while ((count = input.read()) != -1) {
            var old = new ArrayList<RememberedDart>();
            for (int i=0; i<count; i++)
                old.add(new RememberedDart(new Point(input.readDouble(), -input.readDouble()), false));
            var before = image(input, old);
            var after = image(input, old);
            var raw = new float[160*160*6];
            ByteBuffer.wrap(input.readNBytes(raw.length*4)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(raw);
            var arrival = new VideoArrival((a,b) -> ShaftContact.INSTANCE.fullBoard(raw), null);
            arrival.read(before, old, false, 1000);
            arrival.finish(1000, true, false, List.of());
            arrival.read(after, old, false, 1400);
            arrival.finish(1400, true, false, List.of());
            var found = arrival.read(after, old, false, 1800).getTemporal();
            // The target enters only after the eligibility decision.
            var target = new Point(input.readDouble(), input.readDouble());
            var board = BoardGeometry.INSTANCE;
            System.out.println(found == null ? "skip" :
                board.hitInPicture(found.getBoard()).equals(board.hitInPicture(target)) ? "same" : "other");
        }
    }
}
