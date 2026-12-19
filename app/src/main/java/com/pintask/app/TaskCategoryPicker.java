package com.pintask.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputFilter;
import android.widget.EditText;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Simple category picker, independent of work/job/patient grouping. */
final class TaskCategoryPicker {
    private TaskCategoryPicker(){}

    static void choose(Activity activity,Consumer<String> selected) {
        List<String> options=new ArrayList<>();
        options.add("Uncategorized");
        try(TaskStore store=new TaskStore(activity)){options.addAll(store.categories());}
        options.add("+ Create category…");
        new AlertDialog.Builder(activity).setTitle("Category")
                .setItems(options.toArray(new String[0]),(d,index)->{
                    if(index==0){selected.accept("");return;}
                    if(index<options.size()-1){selected.accept(options.get(index));return;}
                    EditText input=new EditText(activity);
                    input.setSingleLine(true);
                    input.setHint("e.g. Holidays");
                    input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(32)});
                    AlertDialog dialog=new AlertDialog.Builder(activity)
                            .setTitle("New category").setView(input)
                            .setPositiveButton("Save",null)
                            .setNegativeButton("Cancel",null).create();
                    dialog.show();
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                        try(TaskStore store=new TaskStore(activity)){
                            String name=store.createCategory(input.getText().toString());
                            selected.accept(name);dialog.dismiss();
                        }catch(IllegalArgumentException ex){
                            input.setError(ex.getMessage());
                        }
                    });
                }).setNegativeButton("Cancel",null).show();
    }

    static String label(String category) {
        return category==null||category.isEmpty()?"Uncategorized":category;
    }
}
