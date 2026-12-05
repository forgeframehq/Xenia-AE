package org.xeniaae;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;

/**
 * Library page: a hero banner for the selected game with its actions, and a
 * horizontal row of covers underneath. Tapping or focusing a cover selects it;
 * tapping the selected cover (or Play) launches it; long-press opens options.
 */
public class GameGridFragment extends Fragment {

    /** Index into MainActivity.sGames of the selected game; survives page changes. */
    private static int sSelected = 0;

    private GameAdapter mAdapter;
    private RecyclerView mGrid;
    private TextView mEmptyText;
    private TextView mHeader;
    private View mHero;
    private ImageView mHeroArt;
    private TextView mHeroTitle;
    private TextView mHeroSub;

    /** Indices into MainActivity.sGames that match the current search. */
    private final ArrayList<Integer> mVisible = new ArrayList<>();
    private String mFilter = "";

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater,
                             @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_game_grid, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        mGrid = view.findViewById(R.id.grid_games);
        mEmptyText = view.findViewById(R.id.text_empty);
        mHeader = view.findViewById(R.id.text_my_games);
        mHero = view.findViewById(R.id.hero);
        mHeroArt = view.findViewById(R.id.hero_art);
        mHeroTitle = view.findViewById(R.id.hero_title);
        mHeroSub = view.findViewById(R.id.hero_sub);

        mGrid.setLayoutManager(new LinearLayoutManager(
                requireContext(), LinearLayoutManager.HORIZONTAL, false));
        mAdapter = new GameAdapter();
        mGrid.setAdapter(mAdapter);

        view.findViewById(R.id.btn_play).setOnClickListener(v -> launchSelected());
        view.findViewById(R.id.btn_game_settings).setOnClickListener(v -> openGameSettings());
        view.findViewById(R.id.btn_options).setOnClickListener(v -> openOptions(sSelected));

        refresh();
    }

    /** Called by the search box in the top bar. */
    public void setFilter(String filter) {
        mFilter = filter == null ? "" : filter.trim().toLowerCase();
        refresh();
    }

    public void refresh() {
        if (mAdapter == null) return;
        mVisible.clear();
        for (int i = 0; i < MainActivity.sGames.size(); i++) {
            final String title = MainActivity.sGames.get(i).title;
            if (mFilter.isEmpty() || (title != null && title.toLowerCase().contains(mFilter))) {
                mVisible.add(i);
            }
        }
        if (!mVisible.contains(sSelected)) {
            sSelected = mVisible.isEmpty() ? 0 : mVisible.get(0);
        }
        mAdapter.notifyDataSetChanged();
        updateHero();
    }

    @Nullable
    private MainActivity.GameEntry selectedGame() {
        if (sSelected < 0 || sSelected >= MainActivity.sGames.size()) return null;
        if (!mVisible.contains(sSelected)) return null;
        return MainActivity.sGames.get(sSelected);
    }

    private void updateHero() {
        if (mHero == null) return;
        final boolean libraryEmpty = MainActivity.sGames.isEmpty();
        final MainActivity.GameEntry game = selectedGame();

        mEmptyText.setVisibility(libraryEmpty ? View.VISIBLE : View.GONE);
        mHero.setVisibility(libraryEmpty ? View.GONE : View.VISIBLE);
        mGrid.setVisibility(libraryEmpty ? View.GONE : View.VISIBLE);
        mHeader.setVisibility(libraryEmpty ? View.GONE : View.VISIBLE);
        mHeader.setText("My Games (" + mVisible.size() + ")");

        if (game == null) {
            mHeroTitle.setText(libraryEmpty ? "" : "No match");
            mHeroSub.setText("");
            mHeroArt.setImageDrawable(null);
            return;
        }
        mHeroTitle.setText(game.title);
        mHeroSub.setText(game.titleId != null
                ? "Xbox 360  •  " + game.titleId : "Xbox 360");
        BoxArtManager.load(requireContext(), game, mHeroArt);
    }

    private void select(int gameIndex) {
        if (gameIndex == sSelected) return;
        final int oldPos = mVisible.indexOf(sSelected);
        final int newPos = mVisible.indexOf(gameIndex);
        sSelected = gameIndex;
        setRowSelected(oldPos, false);
        setRowSelected(newPos, true);
        updateHero();
    }

    private void setRowSelected(int adapterPos, boolean selected) {
        if (adapterPos < 0 || mGrid == null) return;
        final RecyclerView.ViewHolder holder = mGrid.findViewHolderForAdapterPosition(adapterPos);
        if (holder != null) holder.itemView.setSelected(selected);
    }

    private void launch(MainActivity.GameEntry game) {
        requireActivity().startActivity(EmulatorActivity.createInternalIntent(
                requireContext(), game.uri, game.title, game.titleId));
    }

    private void launchSelected() {
        final MainActivity.GameEntry game = selectedGame();
        if (game != null) launch(game);
    }

    private void openOptions(int gameIndex) {
        if (gameIndex < 0 || gameIndex >= MainActivity.sGames.size()) return;
        GamePropertiesDialog.newInstance(gameIndex)
                .show(requireActivity().getSupportFragmentManager(), GamePropertiesDialog.TAG);
    }

    /** Opens the selected game's own config (a copy of the global one on first use). */
    private void openGameSettings() {
        final MainActivity.GameEntry game = selectedGame();
        if (game == null) return;
        final String titleId = game.titleId != null
                ? game.titleId : GameScanner.peekTitleId(requireContext(), Uri.parse(game.uri));
        if (titleId == null) {
            Toast.makeText(requireContext(), "Couldn't identify this game yet - try again shortly.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        final File config = Application.get_custom_config(titleId);
        if (!config.exists()) {
            config.getParentFile().mkdirs();
            Utils.copy_file(Application.get_global_config_file(), config);
        }
        final Intent intent = new Intent(requireContext(), EmulatorSettings.class);
        intent.putExtra(EmulatorSettings.EXTRA_CONFIG_PATH, config.getAbsolutePath());
        intent.putExtra(EmulatorSettings.EXTRA_GAME_TITLE, game.title);
        startActivity(intent);
    }

    private class GameAdapter extends RecyclerView.Adapter<GameAdapter.ViewHolder> {

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            final View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.card_game, parent, false);
            return new ViewHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            final int gameIndex = mVisible.get(position);
            final MainActivity.GameEntry game = MainActivity.sGames.get(gameIndex);
            holder.title.setText(game.title);
            holder.itemView.setSelected(gameIndex == sSelected);

            // First tap selects, a tap on the selected cover launches.
            holder.itemView.setOnClickListener(v -> {
                if (gameIndex == sSelected) launch(game);
                else select(gameIndex);
            });
            holder.itemView.setOnLongClickListener(v -> {
                select(gameIndex);
                openOptions(gameIndex);
                return true;
            });
            // Controller: moving focus selects, X or Y opens options, A launches.
            holder.itemView.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) select(gameIndex);
            });
            holder.itemView.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_UP) return false;
                if (keyCode == KeyEvent.KEYCODE_BUTTON_X || keyCode == KeyEvent.KEYCODE_BUTTON_Y) {
                    openOptions(gameIndex);
                    return true;
                }
                return false;
            });

            BoxArtManager.load(requireContext(), game, holder.art);
        }

        @Override
        public int getItemCount() { return mVisible.size(); }

        class ViewHolder extends RecyclerView.ViewHolder {
            final TextView title;
            final ImageView art;
            ViewHolder(View v) {
                super(v);
                title = v.findViewById(R.id.text_game_title);
                art = v.findViewById(R.id.image_game_art);
            }
        }
    }
}
