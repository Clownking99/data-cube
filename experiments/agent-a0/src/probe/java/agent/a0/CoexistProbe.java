package agent.a0;

import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** External synthetic probe only; never launches DataCubeFx or opens a connection. */
public final class CoexistProbe {
    public static void main(String[] args)throws Exception{
        Experiment.main(args);
        Class.forName("javafx.scene.control.Control",false,CoexistProbe.class.getClassLoader());
        Class.forName("org.fxmisc.richtext.CodeArea",false,CoexistProbe.class.getClassLoader());
        Class.forName("org.fxmisc.flowless.VirtualizedScrollPane",false,CoexistProbe.class.getClassLoader());
        var drivers=DriverManager.drivers().map(d->d.getClass().getName()).sorted().toList();
        if(!drivers.contains("oracle.jdbc.OracleDriver")||!drivers.contains("org.postgresql.Driver"))throw new AssertionError("JDBC service discovery: "+drivers);
        Json.write(Path.of(args[2]).resolve("coexist.json"),Map.of("javafxClassLoaded",true,"richTextClassLoaded",true,"flowlessClassLoaded",true,"drivers",drivers,"connectionsOpened",0,"desktopLaunched",false));
    }
}
