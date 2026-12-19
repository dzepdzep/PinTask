package com.pintask.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.util.Base64;
import android.widget.Toast;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Opt-in sharing of an immutable reminder invitation, not cloud account sync.
 * The receiver explicitly accepts; both phones then schedule their own alarm.
 * Task completion/snooze/edits remain local until a secure backend exists.
 */
final class TaskShare {
    private TaskShare(){}
    private static final String PREFIX="PINTASK-SHARE:1:";
    private static final Pattern CODE=Pattern.compile("PINTASK-SHARE:1:([a-zA-Z0-9_-]{20,2500})");

    static final class Invitation {
        final String id,title,category;
        final long dueAt;
        final int before;
        Invitation(String id,String title,long dueAt,int before,String category){
            this.id=id;this.title=title;this.dueAt=dueAt;this.before=before;this.category=category;
        }
    }

    static Invitation invitation(TaskStore.Task task) {
        if(task==null || task.shiftRunId!=0 || task.done || task.dueAt<=0 ||
                task.notifyBeforeMinutes<0 || task.recurrence!=0)
            throw new IllegalArgumentException("Share a future, one-time personal reminder");
        validate(task.title,task.dueAt,task.notifyBeforeMinutes,task.category);
        return new Invitation(UUID.randomUUID().toString(),task.title,task.dueAt,
                task.notifyBeforeMinutes,task.category);
    }

    static String encode(Invitation share){
        validate(share.title,share.dueAt,share.before,share.category);
        try{
            JSONObject data=new JSONObject();
            data.put("v",1);data.put("id",share.id);data.put("title",share.title);
            data.put("dueAt",share.dueAt);data.put("before",share.before);
            data.put("category",share.category);
            String payload=Base64.encodeToString(data.toString().getBytes(StandardCharsets.UTF_8),
                    Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);
            return PREFIX+payload;
        }catch(Exception e){throw new IllegalArgumentException("Could not encode reminder",e);}
    }

    static Invitation decode(String text){
        if(text==null || text.length()>8000)throw new IllegalArgumentException("Invalid shared reminder");
        Matcher match=CODE.matcher(text);
        if(!match.find())throw new IllegalArgumentException("No PinTask invitation found");
        try{
            String json=new String(Base64.decode(match.group(1),
                    Base64.URL_SAFE|Base64.NO_WRAP),StandardCharsets.UTF_8);
            JSONObject data=new JSONObject(json);
            if(data.getInt("v")!=1)throw new IllegalArgumentException("Unsupported invitation version");
            String id=data.getString("id");
            if(!id.matches("[0-9a-fA-F-]{36}"))throw new IllegalArgumentException("Invalid invitation ID");
            String title=data.getString("title");
            long dueAt=data.getLong("dueAt");
            int before=data.getInt("before");
            String category=data.optString("category","");
            validate(title,dueAt,before,category);
            return new Invitation(id,title,dueAt,before,category);
        }catch(IllegalArgumentException ex){throw ex;}
        catch(Exception ex){throw new IllegalArgumentException("Unreadable shared reminder",ex);}
    }

    private static void validate(String title,long dueAt,int before,String category){
        if(title==null||title.trim().isEmpty()||title.length()>160)
            throw new IllegalArgumentException("Invalid shared task name");
        if(dueAt<=System.currentTimeMillis() || before<0 || before>1440 ||
                dueAt-before*60_000L<=System.currentTimeMillis())
            throw new IllegalArgumentException("Shared reminder time has passed");
        TaskStore.cleanCategory(category);
    }

    static boolean hasInvitation(String text){
        return text!=null&&text.contains(PREFIX);
    }

    static void send(Activity activity,TaskStore.Task task){
        try{
            Invitation invitation=invitation(task);
            String local=Instant.ofEpochMilli(invitation.dueAt)
                    .atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm"));
            String message="PinTask reminder (open PinTask → More → Import shared reminder):\n"+
                    invitation.title+"\nDue: "+local+
                    "\nAlarm: "+(invitation.before==0?"At task time":
                    invitation.before+" min earlier")+
                    (invitation.category.isEmpty()?"":"\nCategory: "+invitation.category)+
                    "\n\n"+encode(invitation)+
                    "\n\nCopy this whole message and import it in PinTask. Both phones will alarm at the same time after acceptance; Done/Snooze changes do not sync.";
            Intent send=new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT,message);
            activity.startActivity(Intent.createChooser(send,"Share reminder with…"));
        }catch(IllegalArgumentException error){
            Toast.makeText(activity,error.getMessage(),Toast.LENGTH_LONG).show();
        }
    }

    static void review(Activity activity,String text,Runnable imported){
        final Invitation invite;
        try{invite=decode(text);}
        catch(IllegalArgumentException e){
            new AlertDialog.Builder(activity).setTitle("Import shared reminder")
                    .setMessage(e.getMessage()).setPositiveButton("OK",null).show();
            return;
        }
        String local=Instant.ofEpochMilli(invite.dueAt).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm"));
        new AlertDialog.Builder(activity).setTitle("Accept shared reminder?")
                .setMessage(invite.title+"\n\nDue: "+local+"\nAlarm: "+
                        (invite.before==0?"At task time":invite.before+" minutes earlier")+
                        "\nCategory: "+TaskCategoryPicker.label(invite.category)+
                        "\n\nThis copies the reminder to this phone. Both phones will ring separately, but completing or snoozing it won't synchronize.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Add to my PinTask",(d,w)->{
                    try(TaskStore store=new TaskStore(activity)){
                        TaskStore.Task task=store.importShared(invite.id,invite.title,invite.dueAt,
                                invite.before,invite.category);
                        ReminderScheduler.schedule(activity,task);
                        TaskNotifications.syncAll(activity);
                        TaskWidget.refreshAll(activity);
                        if(imported!=null)imported.run();
                        Toast.makeText(activity,"Shared reminder added",Toast.LENGTH_SHORT).show();
                    }catch(IllegalArgumentException ex){
                        Toast.makeText(activity,ex.getMessage(),Toast.LENGTH_LONG).show();
                    }
                }).show();
    }
}
