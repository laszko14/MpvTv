package is.xyz.mpv;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;

import android.view.View;

import is.xyz.filepicker.FilePickerFragment;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MPVFilePickerFragment extends FilePickerFragment {

    private File rootPath = new File("/");
    /** Set if a series is continued, see {@link FilePickerActivity#EXTRA_SERIES_TOP} */
    private @Nullable File seriesTop;

    MPVFilePickerFragment() {
        USE_ALL_FILE_ACCESS = BuildConfig.FLAVOR.equals("allstorage");
    }

    @Override
    public void onClickCheckable(@NonNull View v, @NonNull FileViewHolder vh) {
        mListener.onFilePicked(vh.file);
    }

    @Override
    protected String getStorageKey(@NonNull File path) {
        return path.getAbsolutePath();
    }

    @NonNull
    @Override
    public File getRoot() {
        return rootPath;
    }

    public void setRoot(@NonNull File path) {
        rootPath = path;
    }

    public void setSeriesTop(@Nullable File path) {
        seriesTop = path;
    }

    public boolean isBackTop() {
        return mCurrentPath.equals(getRoot()) || mCurrentPath.equals(seriesTop);
    }

    @Override
    protected int findStartIndex(@NonNull List<File> data) {
        if (seriesTop == null)
            return -1;
        List<String> videos = new ArrayList<>();
        List<Integer> positions = new ArrayList<>();
        for (int i = 0; i < data.size(); i++) {
            String name = data.get(i).getName();
            String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            if (data.get(i).isDirectory() || !Utils.INSTANCE.getVIDEO_EXTENSIONS().contains(extension))
                continue;
            videos.add(data.get(i).getAbsolutePath());
            positions.add(i);
        }
        int next = WatchProgress.findNext(requireContext(), videos);
        return next == -1 ? -1 : positions.get(next);
    }

    private @NonNull String makeRelative(@NonNull String path) {
        String head = getRoot().toString();
        if (path.equals(head))
            return "";
        if (!head.endsWith("/"))
            head += "/";
        return path.startsWith(head) ? path.substring(head.length()) : path;
    }

    @Override
    public void onChangePath(File file) {
        ActionBar bar = ((AppCompatActivity)getActivity()).getSupportActionBar();
        if (file == null || bar == null)
            return;
        String path = makeRelative(file.getPath());
        bar.setTitle(path.isEmpty() ? getString(R.string.main_files) : file.getName());
        bar.setSubtitle(path.replace("/", " / "));
    }
}
