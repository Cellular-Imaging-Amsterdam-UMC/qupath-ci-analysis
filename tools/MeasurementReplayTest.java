package qupath.ext.cianalysis;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Run with java -ea and the CI Python interpreter path as argument one. */
public class MeasurementReplayTest {
    private static Path input(Path folder, String name, boolean saveTables, String file) throws Exception {
        Path archive=folder.resolve(name+".zip");
        try (var zip=new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("run.json"));
            zip.write(("{\"version\":1,\"exit_code\":0,\"measurement_snapshots\":"+saveTables+"}").getBytes());
            zip.putNextEntry(new ZipEntry("request.json"));
            zip.write(("{\"version\":1,\"sources\":{\"annotations\":{\"path\":\""+file+"\"}}}").getBytes());
            zip.putNextEntry(new ZipEntry("input/annotations.tsv"));
            zip.write("Area\n127\n".getBytes());
            zip.putNextEntry(new ZipEntry("script.py"));
            zip.write("raise RuntimeError('Never run the archived script')".getBytes());
        }
        return archive;
    }

    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory("ci-replay-test");
        var archive=input(root,"good",true,"input/annotations.tsv");
        assert WorkflowAnalysis.canReplay(archive,false);
        assert !WorkflowAnalysis.canReplay(input(root,"missing",false,"input/annotations.tsv"),false);
        assert !WorkflowAnalysis.canReplay(input(root,"invalid",true,"input/../annotations.tsv"),false);
        assert !WorkflowAnalysis.canReplay(input(root,"wrong",true,"input/missing.tsv"),false);
        var config=new JsonObject();
        config.addProperty("python",args[0]);
        config.addProperty("scriptName","new.py");
        config.addProperty("script","""
                import json,sys
                from pathlib import Path
                req=Path(sys.argv[1])
                source=json.loads(req.read_text())['sources']['annotations']['path']
                value=int((req.parent/source).read_text().splitlines()[1])
                (req.parent/'output/new.csv').write_text('Double\\n'+str(2*value)+'\\n')
                """);
        var out=Files.createDirectory(root.resolve("new"));
        WorkflowAnalysis.replay(null,archive,Map.of(),config,out,()->false,(p,s)->{});
        var result=out.resolve("analysis.zip");
        assert WorkflowAnalysis.canReplay(result,false);
        try (var zip=new ZipFile(result.toFile())) {
            var run=JsonParser.parseString(new String(zip.getInputStream(zip.getEntry("run.json")).readAllBytes())).getAsJsonObject();
            String file=run.getAsJsonArray("artifacts").get(0).getAsJsonObject().get("path").getAsString();
            assert new String(zip.getInputStream(zip.getEntry(file)).readAllBytes()).contains("254");
            assert new String(zip.getInputStream(zip.getEntry("script.py")).readAllBytes()).contains("new.csv");
        }
        System.out.println("MEASUREMENT_REPLAY_OK");
    }
}
