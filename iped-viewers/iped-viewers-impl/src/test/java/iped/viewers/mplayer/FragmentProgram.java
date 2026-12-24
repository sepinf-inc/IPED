package iped.viewers.mplayer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the programs of {@link VideoShader} as a graphics card does, for a pixel
 * of a window where MPlayer draws a picture. Just what those programs use of the
 * language of ARB_fragment_program is understood: anything else is an error.
 */
class FragmentProgram {

    /**
     * A plane of a picture: values from 0 to 1, by rows.
     */
    record Plane(int width, int height, double[] values) {

        /**
         * As the filter GL_LINEAR, without anything out of the edges.
         */
        double get(double x, double y) {
            double px = x * width - 0.5;
            double py = y * height - 0.5;
            double fx = px - Math.floor(px);
            double fy = py - Math.floor(py);
            int ix = (int) Math.floor(px);
            int iy = (int) Math.floor(py);
            double top = at(ix, iy) * (1 - fx) + at(ix + 1, iy) * fx;
            double bottom = at(ix, iy + 1) * (1 - fx) + at(ix + 1, iy + 1) * fx;
            return top * (1 - fy) + bottom * fy;
        }

        private double at(int x, int y) {
            return values[Math.max(0, Math.min(height - 1, y)) * width + Math.max(0, Math.min(width - 1, x))];
        }
    }

    private final List<String[]> instructions = new ArrayList<>();

    FragmentProgram(String text) {
        String[] lines = text.split("\n");
        if (!lines[0].equals("!!ARBfp1.0") || !lines[lines.length - 1].equals("END")) {
            throw new IllegalArgumentException("Not a program");
        }
        for (int i = 1; i < lines.length - 1; i++) {
            if (lines[i].isEmpty()) {
                continue;
            }
            if (!lines[i].endsWith(";")) {
                throw new IllegalArgumentException(lines[i]);
            }
            String line = lines[i].substring(0, lines[i].length() - 1);
            int space = line.indexOf(' ');
            List<String> parts = new ArrayList<>(List.of(line.substring(0, space)));
            // Commas out of vectors
            for (String operand : line.substring(space + 1).split(",(?![^{]*})")) {
                parts.add(operand.trim());
            }
            instructions.add(parts.toArray(new String[0]));
        }
    }

    /**
     * Draws a pixel.
     *
     * @param x
     *            of the pixel in the window, from the left.
     * @param y
     *            of the pixel in the window, from the top.
     * @param flipped
     *            if MPlayer draws the first row at the bottom.
     * @return red, green and blue, from 0 to 255.
     */
    double[] draw(double x, double y, int windowWidth, int windowHeight, boolean flipped, Plane... planes) {
        Map<String, double[]> registers = new HashMap<>();
        // As vo_gl.c does with -nokeepaspect: the picture is in all the window
        double textureY = flipped ? 1 - y / windowHeight : y / windowHeight;
        registers.put("fragment.texcoord[0]", new double[] { x / windowWidth, textureY, 0, 1 });
        registers.put("fragment.position", new double[] { x, windowHeight - y, 0.5, 1 });
        registers.put("result.color", new double[4]);
        // As exact as in the cards
        registers.replaceAll((name, value) -> Arrays.stream(value).map(v -> (float) v).toArray());
        for (String[] instruction : instructions) {
            run(instruction, registers, planes);
        }
        double[] color = registers.get("result.color");
        if (color[3] != 1) {
            throw new IllegalStateException("Transparent");
        }
        double[] result = new double[3];
        for (int i = 0; i < 3; i++) {
            result[i] = Math.max(0, Math.min(1, color[i])) * 255;
        }
        return result;
    }

    private void run(String[] parts, Map<String, double[]> registers, Plane[] planes) {
        String operation = parts[0];
        boolean saturated = operation.endsWith("_SAT");
        if (saturated) {
            operation = operation.substring(0, operation.length() - 4);
        }
        double[] result = new double[4];
        switch (operation) {
            case "OPTION":
                return;
            case "PARAM":
                String[] parameter = parts[1].split(" = ");
                registers.put(parameter[0], get(parameter[1], registers));
                return;
            case "TEMP":
                for (int i = 1; i < parts.length; i++) {
                    registers.put(parts[i], new double[] { Double.NaN, Double.NaN, Double.NaN, Double.NaN });
                }
                return;
            case "TEX":
                double[] at = get(parts[2], registers);
                if (!parts[4].equals("2D")) {
                    throw new IllegalArgumentException(parts[4]);
                }
                double value = planes[parts[3].charAt("texture[".length()) - '0'].get(at[0], at[1]);
                result = new double[] { value, value, value, 1 };
                break;
            case "SWZ":
                double[] source = get(parts[2], registers);
                for (int i = 0; i < 4; i++) {
                    String from = parts[3 + i];
                    double sign = from.startsWith("-") ? -1 : 1;
                    char name = from.charAt(from.length() - 1);
                    result[i] = name == '0' ? 0 : name == '1' ? sign : sign * source["xyzw".indexOf(name)];
                }
                break;
            case "RCP":
            case "EX2":
            case "POW":
                // Of one component, given with its name
                double a = getScalar(parts[2], registers);
                double b = operation.equals("POW") ? getScalar(parts[3], registers) : 0;
                double scalar = operation.equals("RCP") ? 1 / a : operation.equals("EX2") ? Math.pow(2, a)
                        : Math.pow(a, b);
                result = new double[] { scalar, scalar, scalar, scalar };
                break;
            default:
                double[][] operands = new double[parts.length - 2][];
                for (int i = 0; i < operands.length; i++) {
                    operands[i] = get(parts[2 + i], registers);
                }
                result = calculate(operation, operands);
        }
        // Just the components written
        int dot = parts[1].indexOf('.', parts[1].startsWith("result.") ? "result.color".length() : 0);
        String name = dot < 0 ? parts[1] : parts[1].substring(0, dot);
        String written = dot < 0 ? "xyzw" : getComponents(parts[1].substring(dot + 1));
        double[] register = registers.get(name).clone();
        for (char component : written.toCharArray()) {
            int i = "xyzw".indexOf(component);
            register[i] = (float) (saturated ? Math.max(0, Math.min(1, result[i])) : result[i]);
        }
        registers.put(name, register);
    }

    private static double[] calculate(String operation, double[][] operands) {
        double[] a = operands[0];
        double[] b = operands.length > 1 ? operands[1] : null;
        double[] c = operands.length > 2 ? operands[2] : null;
        double[] result = new double[4];
        if (operation.equals("DP3") || operation.equals("DP4")) {
            double sum = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + (operation.equals("DP4") ? a[3] * b[3] : 0);
            return new double[] { sum, sum, sum, sum };
        }
        for (int i = 0; i < 4; i++) {
            switch (operation) {
                case "MOV":
                    result[i] = a[i];
                    break;
                case "ABS":
                    result[i] = Math.abs(a[i]);
                    break;
                case "FLR":
                    result[i] = Math.floor(a[i]);
                    break;
                case "ADD":
                    result[i] = a[i] + b[i];
                    break;
                case "SUB":
                    result[i] = a[i] - b[i];
                    break;
                case "MUL":
                    result[i] = a[i] * b[i];
                    break;
                case "MIN":
                    result[i] = Math.min(a[i], b[i]);
                    break;
                case "MAX":
                    // The other one if one is not a number, not used yet
                    result[i] = Double.isNaN(a[i]) ? b[i] : Double.isNaN(b[i]) ? a[i] : Math.max(a[i], b[i]);
                    break;
                case "MAD":
                    result[i] = a[i] * b[i] + c[i];
                    break;
                case "CMP":
                    result[i] = a[i] < 0 ? b[i] : c[i];
                    break;
                default:
                    throw new IllegalArgumentException(operation);
            }
        }
        return result;
    }

    private static double getScalar(String operand, Map<String, double[]> registers) {
        if (!operand.matches(".*\\.[xyzwrgba]")) {
            throw new IllegalArgumentException("Without a component: " + operand);
        }
        return get(operand, registers)[0];
    }

    private static String getComponents(String names) {
        return names.replace('r', 'x').replace('g', 'y').replace('b', 'z').replace('a', 'w');
    }

    private static double[] get(String operand, Map<String, double[]> registers) {
        if (operand.startsWith("-")) {
            double[] value = get(operand.substring(1), registers);
            return new double[] { -value[0], -value[1], -value[2], -value[3] };
        }
        if (operand.startsWith("{")) {
            String[] numbers = operand.substring(1, operand.length() - 1).split(",");
            double[] value = new double[4];
            for (int i = 0; i < 4; i++) {
                value[i] = Double.parseDouble(numbers[i].trim());
            }
            return value;
        }
        double[] value = registers.get(operand);
        if (value != null) {
            return value;
        }
        int dot = operand.lastIndexOf('.');
        value = dot < 0 ? null : registers.get(operand.substring(0, dot));
        if (value == null) {
            throw new IllegalArgumentException("Unknown: " + operand);
        }
        String components = getComponents(operand.substring(dot + 1));
        if (components.length() == 1) {
            components = components.repeat(4);
        }
        double[] result = new double[4];
        for (int i = 0; i < 4; i++) {
            result[i] = value["xyzw".indexOf(components.charAt(i))];
        }
        return result;
    }
}
