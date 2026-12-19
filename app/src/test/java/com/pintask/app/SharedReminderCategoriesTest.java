package com.pintask.app;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.widget.Toast;
import java.time.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

/** Family sharing is an explicitly accepted *copy*, never fake cloud sync. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
public class SharedReminderCategoriesTest {
    private Context context;
    private TaskStore store;
    private long due;

    @Before public void setup(){
        context=RuntimeEnvironment.getApplication();
        context.deleteDatabase("pintask.db");
        context.getSharedPreferences("settings",0).edit().clear()
                .putBoolean("startup_access_reviewed_v31",true)
                .putBoolean("interactive_shift_guide_v29",true).commit();
        context.getSystemService(NotificationManager.class).cancelAll();
        store=new TaskStore(context);
        due=System.currentTimeMillis()+2*60*60_000L;
    }
    @After public void close(){store.close();}

    @Test public void initialCategoriesAndCustomCategoryAreDistinctFromJobGroups(){
        assertTrue(store.categories().contains("Family"));
        assertTrue(store.categories().contains("Shopping"));
        assertTrue(store.categories().contains("Home"));
        assertTrue(store.categories().contains("Work"));
        TaskStore.Task task=store.add("Buy milk",1,due,0,15);
        assertEquals("",task.category);
        TaskStore.Task updated=store.setCategory(task.id,"Family");
        assertEquals("Family",updated.category);
        assertEquals("",updated.group);
        assertEquals(due-15*60_000L,updated.notificationAt());
        store.createCategory("Holidays");
        assertTrue(store.categories().contains("Holidays"));
        assertEquals("Holidays",store.setCategory(task.id,"Holidays").category);
        assertThrows(IllegalArgumentException.class,()->store.createCategory(" "));
        assertThrows(IllegalArgumentException.class,
                ()->store.createCategory("bad\nvalue"));
        assertEquals("Family",store.createCategory("Family"));
    }

    @Test public void categoriesSurviveRepeatAndRoutineCopy() {
        TaskStore.Task task=store.setCategory(store.add("Weekly bills",1,due,0,15).id,"Home");
        TaskStore.Task repeated=store.repeat(task.id,due+86_400_000L,0,15);
        assertEquals("Home",repeated.category);
    }

    @Test public void encodedReminderPreservesAbsoluteAlarmAndCategory(){
        TaskStore.Task source=store.setCategory(store.add("Pick up child",1,due,0,5).id,"Family");
        TaskShare.Invitation invite=TaskShare.invitation(source);
        String payload=TaskShare.encode(invite);
        TaskShare.Invitation received=TaskShare.decode("Sent from WhatsApp:\n"+payload+"\nend");
        assertEquals(source.title,received.title);
        assertEquals(source.dueAt,received.dueAt);
        assertEquals(5,received.before);
        assertEquals("Family",received.category);
        assertEquals(invite.id,received.id);
        int before=store.activeAll().size();
        TaskGroups.select(context,"Clinic"); // recipient happens to have work selected
        TaskStore.Task copy=store.importShared(received.id,received.title,
                received.dueAt,received.before,received.category);
        assertEquals(before+1,store.activeAll().size());
        assertEquals(source.notificationAt(),copy.notificationAt());
        assertEquals("Family",copy.category);
        assertEquals("Imported reminder must be personal","",copy.group);
        assertNotEquals("Import must be an independent task",source.id,copy.id);
        assertThrows(IllegalArgumentException.class,()->store.importShared(received.id,
                received.title,received.dueAt,received.before,received.category));
    }

    @Test public void receivingRequiresConfirmationAndSchedulesOnce(){
        TaskStore.Task task=store.add("Take bins out",1,due,0,15);
        String payload=TaskShare.encode(TaskShare.invitation(task));
        try(var controller=Robolectric.buildActivity(ShiftActivity.class).setup()){
            int before=store.activeAll().size();
            TaskShare.review(controller.get(),payload,()->{});
            AlertDialog confirmation=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(confirmation);
            assertEquals(before,store.activeAll().size());
            confirmation.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(before,store.activeAll().size());
            TaskShare.review(controller.get(),payload,()->{});
            confirmation=ShadowAlertDialog.getLatestAlertDialog();
            confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(before+1,store.activeAll().size());
            TaskStore.Task imported=store.activeAll().stream()
                    .filter(t->t.id!=task.id).findFirst().orElseThrow();
            assertEquals(task.notificationAt(),imported.notificationAt());
            assertEquals(15,imported.notifyBeforeMinutes);
            // ShiftActivity.onResume also schedules the source task, so both
            // independently owned reminders should have their own alarm.
            assertEquals(2,Shadows.shadowOf(context.getSystemService(AlarmManager.class))
                    .getScheduledAlarms().size());
            TaskShare.review(controller.get(),payload,()->{});
            ShadowAlertDialog.getLatestAlertDialog()
                    .getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(before+1,store.activeAll().size());
        }
    }

    @Test public void malformedInvitationAndPastAlarmAreRejected(){
        assertFalse(TaskShare.hasInvitation("buy groceries tomorrow"));
        assertThrows(IllegalArgumentException.class,()->TaskShare.decode("random text"));
        assertThrows(IllegalArgumentException.class,
                ()->TaskShare.decode("PINTASK-SHARE:1:broken"));
        assertThrows(IllegalArgumentException.class,()->TaskShare.encode(
                new TaskShare.Invitation(UUID.randomUUID().toString(),
                        "past task",System.currentTimeMillis()-1000,0,"Family")));
        assertThrows(IllegalArgumentException.class,()->TaskShare.encode(
                new TaskShare.Invitation(UUID.randomUUID().toString(),
                        "future but early alert is past",System.currentTimeMillis()+60_000L,5,"Family")));
        assertThrows(IllegalArgumentException.class,()->TaskShare.invitation(
                store.add("Untimed")));
        assertThrows(IllegalArgumentException.class,()->TaskShare.invitation(
                store.add("Recurring",1,due,1,0)));
    }

    @Test public void backupPreservesCategoryAndReadsLegacyBackup() throws Exception {
        TaskStore.Task task=store.setCategory(store.add("Buy flour",1,due,0,5).id,"Shopping");
        store.createCategory("Pets");
        String json=BackupData.export(store);
        assertTrue(json.contains("\"categories\""));
        store.delete(task.id);
        BackupData.restore(store,json);
        TaskStore.Task restored=store.find(task.id);
        assertNotNull(restored);
        assertEquals("Shopping",restored.category);
        assertTrue(store.categories().contains("Pets"));

        JSONObject older=new JSONObject(json);
        older.remove("categories");
        JSONArray tasks=older.getJSONArray("tasks");
        for(int i=0;i<tasks.length();i++)tasks.getJSONObject(i).remove("task_category");
        BackupData.restore(store,older.toString());
        assertEquals("",store.find(task.id).category);
        assertTrue("Legacy backup restores built-in categories",
                store.categories().contains("Family"));
    }

    @Test public void oldDatabaseVersionUpgradesWithoutRemovingTasks(){
        TaskStore.Task original=store.setCategory(store.add("Original task").id,"Home");
        store.getWritableDatabase().setVersion(9);
        store.close();
        try(TaskStore migrated=new TaskStore(context)){
            assertEquals("Original task",migrated.find(original.id).title);
            assertEquals("Home",migrated.find(original.id).category);
            assertTrue(migrated.categories().contains("Shopping"));
        }
    }
}
