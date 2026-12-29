import com.opendarts.geometry.BoardGeometry;
import com.opendarts.geometry.Point;
import com.opendarts.vision.GrayFrame;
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
        return new FrameDetections(corners, tips, List.of(), true, List.of(), new ColorFrame(640,640,rgb), null, null, false);
    }

    static void motion(DataInputStream input) throws IOException {
        BoardFlow flow = null;
        int reset;
        while ((reset = input.read()) != -1) {
            if (reset == 2) {
                int side = input.readInt();
                var frame = new ColorFrame(960, 720, input.readNBytes(960*720*3));
                var net = new BoardNet() {
                    public int getInputSize() { return side; }
                    public float[] run(float[] pixels) {
                        try {
                            var buffer = ByteBuffer.allocate(pixels.length*4).order(ByteOrder.LITTLE_ENDIAN);
                            buffer.asFloatBuffer().put(pixels);
                            System.out.write(buffer.array());
                            System.out.flush();
                            var out = new float[side/4 * (side/4) * 3];
                            ByteBuffer.wrap(input.readNBytes(out.length*4)).order(ByteOrder.LITTLE_ENDIAN)
                                .asFloatBuffer().get(out);
                            return out;
                        } catch (IOException e) { throw new UncheckedIOException(e); }
                    }
                };
                var look = BoardCalibrator.Companion.video(net).update(frame);
                var line = new StringJoiner(" ");
                if (look.getCorners() != null) {
                    for (var p : look.getCorners()) {
                        line.add(Double.toString(p.getX())).add(Double.toString(p.getY()));
                    }
                }
                System.out.println(line);
                continue;
            }
            var grey = new GrayFrame(480, 360, input.readNBytes(480*360));
            if (reset != 0) {
                var corners = new ArrayList<Point>();
                for (int i=0; i<4; i++) corners.add(new Point(input.readDouble(), input.readDouble()));
                flow = new BoardFlow(grey, corners);
            }
            var pose = flow.track(grey);
            var line = new StringJoiner(" ");
            if (pose != null) {
                for (var p : pose.getCorners()) {
                    line.add(Double.toString(p.getX())).add(Double.toString(p.getY()));
                }
            }
            System.out.println(line);
        }
    }

    public static void main(String[] args) throws IOException {
        var input = new DataInputStream(new BufferedInputStream(System.in));
        if (args.length > 0 && args[0].equals("--motion")) {
            motion(input);
            return;
        }
        int count;
        while ((count = input.read()) != -1) {
            var old = new ArrayList<RememberedDart>();
            for (int i=0; i<count; i++)
                old.add(new RememberedDart(new Point(input.readDouble(), -input.readDouble()), false));
            var before = image(input, old);
            var after = image(input, old);
            var raw = new float[160*160*6];
            ByteBuffer.wrap(input.readNBytes(raw.length*4)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(raw);
            var arrival = new VideoArrival((a,b) -> ShaftContact.INSTANCE.fullBoard(raw), null, null);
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
