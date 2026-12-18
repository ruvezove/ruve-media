package dev.ruve.media;
public final class RecentArtRowsTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static final class Row{byte[] image;}
    public static void main(String[] args){
        RecentArtRows<Row> rows=new RecentArtRows<>();
        Row placeholder=new Row();rows.watch("current",placeholder);
        check(placeholder.image==null);
        check(!rows.update("old","right","right",new byte[]{1},(row,data)->row.image=data));
        check(!rows.update("current","stale","right",new byte[]{2},(row,data)->row.image=data));
        check(!rows.update("current","right","right",null,(row,data)->row.image=data));
        check(placeholder.image==null);
        check(rows.update("current","right","right",new byte[]{3},(row,data)->row.image=data));
        check(placeholder.image[0]==3);
        rows.close();
        check(!rows.update("current","right","right",new byte[]{4},(row,data)->row.image=data));
        check(placeholder.image[0]==3);
        System.out.println("9 open recent thumbnail update checks passed");
    }
}
