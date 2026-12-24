# Mnemonic Schematics

Mnemonic displays are inspired by the original displays found in the control
rooms. They are very simplified (as the whole simulator is a simplification).

Those SVG files in this directory are used to generate the Java2D drawings
used as mnemonic backgrounds in the application. They were drawn using
Inkscape.

The Java panels draw mnemonic backgrounds using generated Java2D classes.
Valves and pumps are drawn onto the GUI with AWT commands directly.

To modify or update mnemonics, the SVG can be modified with the hidden
elements layer visible. Those help to position the JComponent elements in GUI
builder exactly. Hidden layers and hidden elements are ignored by the
converter. Afterwards, run the converter in this directory using only the JDK:

    java MnemonicSvgConverter.java

It converts all SVG files in this directory and writes a file
`<Name>Background.java` next to each SVG file. The converter does not write
into the project; copy the generated file into the package
`com.hartrusion.rbmksim.gui.mnemonic` to replace the previous version.

The converter only supports what the drawings need: layers and groups
(including transformations), paths with straight lines and cubic bezier
curves, circles, ellipses, rectangles without rounded corners and arcs drawn
with the Inkscape circle tool. Line caps, line joins, the miter limit and
dash patterns are taken exactly as set in the SVG. Colors must be one of the
colors defined in `MnemonicColors`. Anything else, like text or transparency,
aborts the conversion of that file with an error message.
