package ca.musicsync.player;

public class ReminderTest {
    public static void main(String[] args){
        // An earlier installation left a timestamp without a version.
        if(Updates.Reminder.hidden(false,18,-1,200,100))throw new AssertionError("legacy timer");
        if(Updates.Reminder.hidden(false,18,17,200,100))throw new AssertionError("new release");
        if(!Updates.Reminder.hidden(false,18,18,200,100))throw new AssertionError("postponed");
        if(Updates.Reminder.hidden(false,18,18,200,200))throw new AssertionError("expired");
        if(Updates.Reminder.hidden(true,18,18,200,100))throw new AssertionError("manual");
        System.out.println("5 reminder checks passed");
    }
}
