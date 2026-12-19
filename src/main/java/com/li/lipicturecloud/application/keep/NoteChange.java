package com.li.lipicturecloud.application.keep;

public record NoteChange(boolean supplied,String value) {
    public NoteChange {
        if (value!=null) {
            if (value.codePoints().anyMatch(c -> c!='\n' && (Character.isISOControl(c)
                    || Character.getType(c)==Character.SURROGATE))) throw KeepApiException.bad();
            value=value.strip();
            if (value.codePointCount(0,value.length())>256) throw KeepApiException.bad();
            if (value.isEmpty()) value=null;
        }
    }
    public static NoteChange absent() { return new NoteChange(false,null); }
    public static NoteChange of(String note) { return new NoteChange(true,note); }
    @Override public String toString() { return "NoteChange[supplied="+supplied+"]"; }
}
