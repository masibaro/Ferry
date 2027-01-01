package com.ferry.sftp.net;

public class RemoteEntry {
    public String name;
    public String path;
    public boolean dir;
    public boolean link;
    public long size;
    public long mtime;
    public String perms = "";
    public String identity = "", revision = "";

    public RemoteEntry() {}

    public RemoteEntry(String name, String path, boolean dir) {
        this.name = name;
        this.path = path;
        this.dir = dir;
    }
}
