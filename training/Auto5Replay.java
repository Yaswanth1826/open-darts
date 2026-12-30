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

    static float[] network(int x, int y, int side, float[] crop) {
        try {
            System.out.println("infer " + x + " " + y + " " + side);
            // Send the production crop itself, including any reflection of
            // both time channels. Position alone does not identify this input.
            if (crop != null) {
                byte[] bytes = new byte[crop.length];
                for (int i=0; i<crop.length; i++) bytes[i] = (byte)Math.round(crop[i]*255);
                System.out.write(bytes);
                System.out.flush();
            }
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

    // Personal can see a reflected board, while the tracker samples changes
    // in the original camera coordinates. Our camera is a canonical flat board.
    static ColorFrame camera(ColorFrame aligned, boolean reflected) {
        if (!reflected) return aligned;
        byte[] source = aligned.getRgb(), result = new byte[source.length];
        for (int i=0; i<640*640; i++) {
            int j = (i/640)*640 + 639-i%640;
            result[i*3] = result[i*3+1] = result[i*3+2] = source[j*3];
        }
        return new ColorFrame(640, 640, result);
    }

    long now;
    MlDartTracker tracker;
    FrameDetections observation;
    static List<Point> hints;

    String run(int version, boolean mirrored, List<RememberedDart> old, FrameDetections before, FrameDetections after,
               boolean verified) {
        boolean fusion = version >= 5;
        var notes = new ArrayList<String>();
        var video = new VideoArrival((a,b) -> ShaftContact.INSTANCE.fullBoard(network(0,0,640,null)),
            s -> { notes.add(s); return Unit.INSTANCE; },
            fusion ? c -> ShaftContact.INSTANCE.decode(c, network(c.getX(), c.getY(),160,c.getPair())) : null);
        video.setMotionSearch(version >= 6);
        video.setTargeted(version >= 7);
        tracker = new MlDartTracker((f, hint) -> video.read(observation, tracker.remembered(), mirrored, now, false, observation == after ? hints : List.of()),
            verified ? MlTrackerConfig.Companion.getVERIFIED() :
                fusion ? MlTrackerConfig.Companion.getAUTO5() : MlTrackerConfig.Companion.getAUTO4());
        tracker.remember(old);
        tracker.setLog(s -> { if (s.startsWith("auto5") || Boolean.getBoolean("trace")) notes.add(s); return Unit.INSTANCE; });
        var cameraBefore = camera(before.getAligned(), mirrored);
        var cameraAfter = camera(after.getAligned(), mirrored);
        var scores = new ArrayList<String>();
        for (int i = 0; i < 7; i++) {
            observation = i<4 ? before : after;
            now = 1000 + 350L*i;
            var events = tracker.process(i<4 ? cameraBefore : cameraAfter, now);
            var landed = new ArrayList<Point>();
            for (var event : events) if (event instanceof TrackerEvent.DartLanded hit) {
                scores.add(hit.getHit().toString() + "@" + (i-3));
                landed.add(hit.getBoard());
            }
            video.finish(now, !tracker.getHandInWay() && events.stream().noneMatch(
                e -> e instanceof TrackerEvent.DartsRemoved), tracker.getHasPendingDart(), landed);
            if (!scores.isEmpty()) break;
        }
        if (Boolean.getBoolean("trace") && version >= 6) System.err.println(notes);
        var mode = notes.stream().anyMatch(s -> s.startsWith("auto5 corrected")) ? "corrected" :
            notes.stream().anyMatch(s -> s.startsWith("auto5 agreement")) ? "fast" :
            notes.stream().anyMatch(s -> s.contains("crop review")) ? "review" : "normal";
        return (scores.isEmpty() ? "-" : String.join(",", scores)) + " " + mode;
    }

    public static void main(String[] args) throws IOException {
        int version = Arrays.asList(args).contains("--auto7") ? 7 : Arrays.asList(args).contains("--auto6") ? 6 : 5;
        boolean verified = Arrays.asList(args).contains("--verified");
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
            boolean mirrored = input.readBoolean();
            hints = new ArrayList<>();
            for (int i=input.readInt(); i>0; i--) hints.add(new Point(input.readDouble(),input.readDouble()));
            var before = new FrameDetections(corners, old.stream().map(it -> pixel(it.getBoard())).toList(),
                List.of(),true,List.of(),image(),null,null,mirrored);
            var after = new FrameDetections(corners, marks, strengths,true,List.of(),image(),null,null,mirrored);
            var baseline = new Auto5Replay().run(verified ? 5 : version-1, mirrored, old, before, after, false);
            System.out.println("next");
            var result = new Auto5Replay().run(version, mirrored, old, before, after, verified);
            System.out.println("target");
            var point = new Point(input.readDouble(), input.readDouble());
            System.out.println("result " + baseline + " " + result + " " + BoardGeometry.INSTANCE.hitInPicture(point));
        }
    }
}
