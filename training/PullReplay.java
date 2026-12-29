import com.opendarts.vision.ml.*;
import java.util.*;
import java.io.*;

/** Exercise the production visual pull check in isolation on rectified phone JPEGs. */
class PullReplay {
    static FrameDetections image(DataInputStream in) throws IOException {
        byte[] grey = new byte[640*640];
        in.readFully(grey);
        byte[] rgb = new byte[grey.length*3];
        for (int i=0; i<rgb.length; i++) rgb[i] = grey[i/3];
        return new FrameDetections(Collections.nCopies(4, null), List.of(), List.of(),
            true, List.of(), new ColorFrame(640,640,rgb), null, null, false);
    }

    public static void main(String[] args) throws IOException {
        var in = new DataInputStream(new BufferedInputStream(System.in));
        var proof = new VisitProof();
        int op;
        while ((op = in.read()) != -1) {
            if (op == 3) {
                proof.cleared();
                continue;
            }
            var view = image(in);
            switch (op) {
                case 0 -> { proof.reset(); proof.baseline(view); }
                case 1 -> proof.landed(view);
                case 2 -> {
                    long start = System.nanoTime();
                    var result = proof.check(view, List.of());
                    long elapsed = System.nanoTime() - start;
                    System.out.println(result.getRemaining() + " " + result.getRemoved() +
                        " " + result.getAccepted() + " " + elapsed);
                }
                default -> throw new IOException("Unknown command");
            }
        }
    }
}
