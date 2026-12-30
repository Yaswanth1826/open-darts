import com.opendarts.vision.ml.*;
import com.opendarts.geometry.Point;
import java.util.*;
import java.io.*;

/** Exercise the production visual pull check in isolation on rectified phone JPEGs. */
class PullReplay {
    static FrameDetections image(DataInputStream in, List<Point> corners) throws IOException {
        byte[] grey = new byte[640*640];
        in.readFully(grey);
        byte[] rgb = new byte[grey.length*3];
        for (int i=0; i<rgb.length; i++) rgb[i] = grey[i/3];
        return new FrameDetections(corners, List.of(), List.of(),
            true, List.of(), new ColorFrame(640,640,rgb), null, null, false);
    }

    public static void main(String[] args) throws IOException {
        var in = new DataInputStream(new BufferedInputStream(System.in));
        var proof = new VisitProof();
        int op;
        while ((op = in.read()) != -1) {
            if (op == 3) {
                proof.cleared(List.of(), 0L);
                continue;
            }
            List<Point> corners = Collections.nCopies(4, null);
            List<Point> darts = new ArrayList<>();
            // Commands 4..6 provide the original camera pose and counted contacts.
            if (op >= 4 && op <= 6) {
                op -= 4;
                int count = in.readUnsignedByte();
                corners = new ArrayList<>();
                for (int i=0; i<4; i++) corners.add(new Point(in.readDouble(), in.readDouble()));
                for (int i=0; i<count; i++) darts.add(new Point(in.readDouble(), in.readDouble()));
            }
            var view = image(in, corners);
            switch (op) {
                case 0 -> { proof.reset(); proof.baseline(view); }
                case 1 -> proof.landed(view);
                case 2 -> {
                    long start = System.nanoTime();
                    var result = proof.check(view, darts);
                    long elapsed = System.nanoTime() - start;
                    System.out.println(result.getRemaining() + " " + result.getRemoved() +
                        " " + result.getAccepted() + " " + elapsed);
                }
                default -> throw new IOException("Unknown command");
            }
        }
    }
}
