package qupath.ext.cianalysis;

import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/** Only explicit status records go to the workflow UI. Ordinary output stays in the run log. */
final class WorkflowScriptProgress {
    private static final Pattern MARKER=Pattern.compile("^CI_PROGRESS\\s+(\\d{1,3})\\s+(.+)$");
    private final String script;
    private final BiConsumer<Double,String> progress;
    private final StringBuilder line=new StringBuilder();
    private int last=-1;

    WorkflowScriptProgress(String script,BiConsumer<Double,String> progress){
        this.script=script;
        this.progress=progress;
    }

    void started(){
        progress.accept(.15,"Running "+script);
    }

    // Process output arrives in arbitrary chunks, even in the middle of a UTF-8 line.
    synchronized void accept(String chunk){
        for(int i=0;i<chunk.length();i++){
            char c=chunk.charAt(i);
            if(c=='\r' || c=='\n')emit();
            else if(line.length()<512)line.append(c);
        }
    }

    private void emit(){
        if(line.isEmpty())return;
        var match=MARKER.matcher(line.toString().strip());
        line.setLength(0);
        if(!match.matches())return;
        int value=Integer.parseInt(match.group(1));
        if(value<last || value>100)return;
        String text=match.group(2).replaceAll("\\p{Cntrl}"," ").strip();
        if(text.isEmpty())return;
        last=value;
        progress.accept(.15+.77*value/100.0,text.substring(0,Math.min(text.length(),240)));
    }

    synchronized void checking(){
        emit();
        progress.accept(.94,"Reading results from "+script);
    }

    String failure(String output,int code){
        String error=output.replaceFirst("(?s)^.*(?=Traceback \\(most recent call last\\):)","")
                .replaceFirst("(?s)\\R[^\\r\\n]+ exited with code -?\\d+\\.\\s*$","").strip();
        if(error.length()>6800)error="…\n"+error.substring(error.length()-6798);
        return script+" failed (exit "+code+")"+(error.isEmpty()?"":"\n"+error);
    }
}
