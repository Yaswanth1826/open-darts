import com.opendarts.geometry.BoardGeometry;
import com.opendarts.geometry.Point;
import com.opendarts.ui.camera.ShaftContact;
import com.opendarts.ui.camera.VideoArrival;
import com.opendarts.vision.TrackerEvent;
import com.opendarts.vision.ml.*;
import java.util.*;
import java.io.*;
import java.nio.*;
import kotlin.Unit;

/** Java bridge for exercising the production Kotlin tracker on the desktop.
 * The Python host runs TFLite only on request, with no access to the target in model inputs. */
class Auto5Replay {
    static final double SCALE = 640*.37628/170;
    static final DataInputStream input = new DataInputStream(new BufferedInputStream(System.in));
    static final List<Point> corners = BoardGeometry.INSTANCE.getMODEL_CALIBRATION_POINTS()
        .stream().map(Auto5Replay::pixel).toList();
    static Point pixel(Point p) { return new Point(320 + SCALE*p.getX(),320 - SCALE*p.getY()); }

    static float[] network(int x, int y, int side) {
        try {
            System.out.println("infer " + x + " " + y + " " + side);
            var output = new float[(side/4)*(side/4)*6];
            ByteBuffer.wrap(input.readNBytes(output.length*4)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(output);
            return output;
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    static ColorFrame image() throws IOException {
        var grey = input.readNBytes(640*640);
        var rgb = new byte[grey.length*3];
        for (int i=0; i<rgb.length; i++) rgb[i] = grey[i/3];
        return new ColorFrame(640,640,rgb);
    }

    long now;
    MlDartTracker tracker;
    FrameDetections observation;

    String run(boolean fusion, List<RememberedDart> old, FrameDetections before, FrameDetections after) {
        var notes = new ArrayList<String>();
        var video = new VideoArrival((a,b) -> ShaftContact.INSTANCE.fullBoard(network(0,0,640)),
            s -> { notes.add(s); return Unit.INSTANCE; },
            fusion ? c -> ShaftContact.INSTANCE.decode(c, network(c.getX(), c.getY(),160)) : null);
        tracker = new MlDartTracker((f, hint) -> video.read(observation, tracker.remembered(), false, now),
            fusion ? MlTrackerConfig.Companion.getAUTO5() : MlTrackerConfig.Companion.getAUTO4());
        tracker.remember(old);
        tracker.setLog(s -> { if (s.startsWith("auto5")) notes.add(s); return Unit.INSTANCE; });
        var scores = new ArrayList<String>();
        for (int i = 0; i < 7; i++) {
            observation = i<4 ? before : after;
            now = 1000 + 350L*i;
            var events = tracker.process(observation.getAligned(), now);
            var landed = new ArrayList<Point>();
            for (var event : events) if (event instanceof TrackerEvent.DartLanded hit) {
                scores.add(hit.getHit().toString() + "@" + (i-3));
                landed.add(hit.getBoard());
            }
            video.finish(now, !tracker.getHandInWay() && events.stream().noneMatch(
                e -> e instanceof TrackerEvent.DartsRemoved), tracker.getHasPendingDart(), landed);
            if (!scores.isEmpty()) break;
        }
        var mode = notes.stream().anyMatch(s -> s.startsWith("auto5 corrected")) ? "corrected" :
            notes.stream().anyMatch(s -> s.startsWith("auto5 agreement")) ? "fast" :
            notes.stream().anyMatch(s -> s.contains("crop review")) ? "review" : "normal";
        return (scores.isEmpty() ? "-" : String.join(",", scores)) + " " + mode;
    }

    public static void main(String[] args) throws IOException {
        int count;
        while ((count = input.read()) != -1) {
            var old = new ArrayList<RememberedDart>();
            for (int i=0; i<count; i++) old.add(new RememberedDart(new Point(input.readDouble(),-input.readDouble()),false));
            var marks = new ArrayList<Point>();
            var strengths = new ArrayList<Float>();
            int n = input.readInt();
            for (int i=0; i<n; i++) {
                marks.add(new Point(input.readDouble(),input.readDouble()));
                strengths.add(input.readFloat());
            }
            var before = new FrameDetections(corners, old.stream().map(it -> pixel(it.getBoard())).toList(),
                List.of(),true,List.of(),image(),null,null);
            var after = new FrameDetections(corners, marks, strengths,true,List.of(),image(),null,null);
            var baseline = new Auto5Replay().run(false, old, before, after);
            System.out.println("next");
            var result = new Auto5Replay().run(true, old, before, after);
            System.out.println("target");
            var point = new Point(input.readDouble(), input.readDouble());
            System.out.println("result " + baseline + " " + result + " " + BoardGeometry.INSTANCE.hitInPicture(point));
        }
    }
}
